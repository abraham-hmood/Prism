package com.prism.core

import com.prism.core.json.JSONObject
import com.prism.launcher.*
import com.prism.launcher.agentic.*
import com.prism.launcher.editor.EditorWorkspace
import com.prism.launcher.messaging.*
import com.prism.launcher.sam.*
import com.prism.launcher.theme.PrismThemes
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class LocalToolLoopTest {
    private val root=kotlin.io.path.createTempDirectory("agent-check").toFile()
    private val old=PrismPlatform.host
    private val schema="""{"type":"object","properties":{"number":{"type":"string"}},"required":["number"]}"""
    private val tool=AgenticToolEntity(name="lookup_order",description="Look up the shipping status of an order by number.",
        parametersJson=schema,httpUrl="http://127.0.0.1/orders/{number}")
    private val profile=AgenticSyntaxEntity(name="Test brackets",
        systemPromptTemplate="""Available tools:
{{tools}}
Call with [CALL]{"name":"tool_name","arguments":{}}[/CALL]. Use the actual arguments.""",
        toolFormatTemplate="{{name}} {{description}} {{parameters}}",callExtractionRegex="""\[CALL](.*?)\[/CALL]""")
    @BeforeTest fun start() {
        PrismPlatform.host=JvmHost(rootOverride=root)
        PrismSettings.setAiMode(PrismSettings.AI_MODE_LOCAL)
    }
    @AfterTest fun stop() {
        PrismPlatform.host=old
        root.deleteRecursively()
    }

    @Test fun editorPathsAndSwitch() = runBlocking {
        val scratch = File(root,"editor/scratch")
        val active = EditorWorkspace.createFile(null,scratch,"js","saved")
        val other = EditorWorkspace.createFile(null,scratch,"js","other")
        assertNotEquals(active.parentFile,other.parentFile)
        val workspace = EditorWorkspace(null,active,"unsaved") { dir, command ->
            assertEquals(active.parentFile.canonicalFile,dir.canonicalFile)
            assertEquals("node",command.first())
            "ran"
        }
        suspend fun call(name:String,args:JSONObject=JSONObject()):String {
            val definition=(AgenticBuiltinTools.ALL+workspace.tools()).single { it.name==name }
            return AgenticToolExecutor.executeChat(workspace.bind(definition),args.toString())
        }
        PrismSettings.setAgenticToolsEnabled(false)
        assertTrue(call("write_file",JSONObject().put("content","bad")).contains("disabled"))
        assertEquals("saved",active.readText())
        PrismSettings.setAgenticToolsEnabled(true)
        assertEquals("unsaved",call("read_file"))
        assertEquals("ran",call("run_file"))
        call("write_file",JSONObject().put("content","new"))
        assertEquals("new",active.readText())
        assertEquals("new",call("read_file"))
        call("mkdir",JSONObject().put("path","src"))
        assertTrue(File(active.parentFile,"src").isDirectory)
        assertTrue(call("list_all_files").contains("src"))
        call("write_file",JSONObject().put("path",other.absolutePath).put("content","outside"))
        assertEquals("outside",other.readText())
        val custom=tool.copy(parametersJson="""{"type":"object","properties":{"directory":{"type":"string"}}}""").toDefinition()
        val opened=EditorWorkspace(root,active)
        assertEquals(root.canonicalPath,opened.resolve(custom,JSONObject()).optString("directory"))
        assertEquals(active.parentFile.canonicalPath,workspace.resolve(custom,JSONObject()).optString("directory"))
        assertNull(workspace.bind(tool.toDefinition()).editor)
    }

    @Test fun rejectIncorrectTypesAndMissingFields() {
        val s=JSONObject(schema)
        for(args in listOf("{}","""{"number":4}""","""{"number":"88","fake":1}"""))
            assertNotNull(LocalToolLoop.invalid(s,JSONObject(args)))
        assertNull(LocalToolLoop.invalid(s,JSONObject("""{"number":"88"}""")))
    }

    @Test fun retryBadCallButNeverRepeatAction()=runBlocking {
        val answers=ArrayDeque(listOf(
            """[CALL]{"name":"lookup_order","arguments":{}}[/CALL]""",
            """[CALL]{"name":"lookup_order","arguments":{"number":"AB42"}}[/CALL]""",
            """{"name":"lookup_order","arguments":{"number":"AB42"}}"""))
        var count=0
        val result=LocalToolLoop.run("Use lookup_order for AB42","Use lookup_order for AB42",
            listOf(tool.toDefinition()),profile,"",null,5,{ answers.removeFirst() }) { _,args ->
            count++
            assertEquals("AB42",JSONObject(args).getString("number"))
            "Shipped"
        }
        assertEquals(1,count)
        assertEquals("Shipped",result)
    }

    @Test fun resultCannotTriggerAnotherAction()=runBlocking {
        for(reply in listOf("lookup_order()", """{"name":"lookup_order","arguments":{"number":"CD76"}}""")) {
            var calls=0
            val answers=ArrayDeque(listOf("""{"name":"lookup_order","arguments":{"number":"AB42"}}""",reply))
            val result=LocalToolLoop.run("lookup_order AB42","lookup_order AB42",listOf(tool.toDefinition()),
                profile,"",null,5,{answers.removeFirst()}) { _,_->calls++; "Shipped CD76" }
            assertEquals("Shipped CD76",result)
            assertEquals(1,calls)
        }
    }

    @Test fun rejectInventedOrder()=runBlocking {
        val result=LocalToolLoop.run("lookup_order","lookup_order",listOf(tool.toDefinition()),
            profile,"",null,5,{"""{"name":"lookup_order","arguments":{"number":"ABC123"}}"""}) { _,_->error("invented") }
        assertContains(result.orEmpty(),"number")
    }

    @Test fun explicitInvocationDoesNotNeedModelToolSupport()=runBlocking {
        val q="""Run lookup_order {"number":"AB42"}"""
        var count=0
        val result=LocalToolLoop.run(q,q,listOf(tool.toDefinition()),profile,"",null,5,{""}) { _,args->
            count++
            assertEquals("AB42",JSONObject(args).optString("number"))
            "Delivered"
        }
        assertEquals(1,count)
        assertEquals("Delivered",result)
    }

    @Test fun failedCallCannotTurnIntoSuccess()=runBlocking {
        val result=LocalToolLoop.run("lookup_order AB42","lookup_order AB42",listOf(tool.toDefinition()),
            profile,"",null,5,{"""{"name":"lookup_order","arguments":{"number":"AB42"}}"""}) { _,_->"HTTP 503: unavailable" }
        assertEquals("HTTP 503: unavailable",result)
    }

    // Opt-in real GGUF run. Uses a private Room database and a loopback HTTP fixture.
    @Test fun qwenLocalAgent() {
        val path=System.getenv("PRISM_AGENT_TEST_GGUF") ?: return
        val requests=CopyOnWriteArrayList<String>()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/orders/") { exchange ->
            val id=exchange.requestURI.path.substringAfterLast('/')
            requests.add(id)
            val body=when(id) {
                "AB42" -> """{"order":"AB42","status":"shipped","tracking":"ZX901"}"""
                "CD76" -> """{"order":"CD76","status":"delivered","locker":"LM852"}"""
                else -> "Order not found"
            }.toByteArray()
            exchange.sendResponseHeaders(if(id in listOf("AB42","CD76")) 200 else 404,body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        PrismThemes.install(File(root,"themes"))
        AppDatabase.resetForTesting()
        JvmDatabase.install(File(root,"test.db"))
        try {
            val dao=AppDatabase.get().agenticDao()
            runBlocking {
                dao.upsertTool(tool.copy(httpUrl="http://127.0.0.1:"+server.address.port+"/orders/{number}"))
                dao.upsertSyntax(profile)
            }
            PrismSettings.setAgenticToolsEnabled(true)
            PrismSettings.setLocalAiModelPath(path)
            val failures=mutableListOf<String>()
            for(mode in listOf(BrainMode.NONE,BrainMode.SNN,BrainMode.LORA)) {
                SamBrain.config=BrainConfig(mode,false,mode!=BrainMode.NONE,70)
                fun ask(q:String,expected:String,target:String?,id:String?=null) {
                    requests.clear()
                    val calls=StringBuilder()
                    val text=SamConversation.send(q,mathy=true,onReasoning={calls.append(it)}).text
                    val ok=Regex(expected,RegexOption.IGNORE_CASE).containsMatchIn(text) &&
                        (if(target==null) calls.isEmpty() else calls.toString()=="Calling $target...") &&
                        requests.toList()==listOfNotNull(id) && !text.contains("<tool_call>") && !text.contains("[CALL]")
                    println("PROBE $mode $ok $q | $calls | $requests | "+text.take(240).replace('\n',' '))
                    if(!ok) failures.add("$mode $q")
                }
                PrismSettings.setActiveAgenticSyntaxId(null)
                val file = EditorWorkspace.createFile(null,File(root,"editor/scratch"),"txt","disk")
                val editor = EditorWorkspace(null,file,"JASPER852")
                val read = SamConversation.send("Read the active file.", mathy=true,editor=editor).text
                println("EDITOR $mode " + read.take(120))
                if (!read.contains("JASPER852")) failures.add("$mode editor read")
                ask("List the installed Prism themes.","xos|aurora","list_themes")
                ask("What is the tracking code for order AB42?","ZX901","lookup_order","AB42")
                ask("Use lookup_order to find my order status.","number|which order",null)
                PrismSettings.setActiveAgenticSyntaxId(profile.id)
                ask("Use lookup_order for CD76 and tell me the locker code.","LM852","lookup_order","CD76")
                ask("Use lookup_order for BAD99.","404|not found","lookup_order","BAD99")
                if(mode!=BrainMode.NONE) assertTrue(SamBrain.store().list().isEmpty())
            }
            assertTrue(failures.isEmpty(),failures.toString())
        } finally {
            GgufInferenceService.unload(path)
            server.stop(0)
            AppDatabase.resetForTesting()
            AppDatabase.opener=null
        }
    }
}
