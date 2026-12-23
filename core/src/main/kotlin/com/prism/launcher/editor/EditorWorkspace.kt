package com.prism.launcher.editor

import com.prism.core.json.JSONObject
import com.prism.launcher.PrismSettings
import com.prism.launcher.agentic.*
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Owned by one Editor chat. Never change the process cwd or the extension-host scope. */
class EditorWorkspace(
    val folder: File?,
    val active: File?,
    buffer: String? = null,
    val changed: (File, String?, String?) -> Unit = { _, _, _ -> },
    private val run: (suspend (File,List<String>) -> String)? = null,
) {
    val directory = folder ?: active?.parentFile
    @Volatile private var content = buffer

    companion object {
        fun createFile(folder:File?, scratch:File, extension:String, initial:String):File {
            require(extension.isNotBlank() && '/' !in extension && '\\' !in extension)
            val root=folder ?: File(scratch,UUID.randomUUID().toString()).also {
                check(it.mkdirs()) { "Cannot create scratch directory" }
            }
            val file=File(root,"untitled-"+UUID.randomUUID().toString().take(8)+"."+extension)
            check(file.createNewFile()) { "Could not create $file" }
            file.writeText(initial)
            return file
        }

        // No model-generated command lines. Resolve a conventional entry point and
        // let the platform show the user the exact command before starting it.
        internal fun command(target:File):List<String>? {
            val file=if(target.isDirectory) {
                val manifest=File(target,"package.json")
                if(manifest.isFile && runCatching {
                    JSONObject(manifest.readText()).optJSONObject("scripts")?.optString("start")?.isNotBlank()==true
                }.getOrDefault(false)) return listOf("npm","start")
                listOf("main.py","index.js","main.js","app.py","run.sh","main.sh")
                    .map { File(target,it) }.firstOrNull { it.isFile } ?: return null
            } else target
            if(!file.isFile) return null
            val runtime=when(file.extension.lowercase()) {
                "js","mjs","cjs" -> "node"
                "py" -> if(File.separatorChar=='\\') "python" else "python3"
                "sh" -> "sh"
                "bash" -> "bash"
                else -> return null
            }
            return listOf(runtime,"./"+file.name)
        }

        suspend fun launch(builder:ProcessBuilder):String=withContext(Dispatchers.IO) {
            if(!PrismSettings.getAgenticToolsEnabled()) return@withContext "Error: Chat tools are disabled."
            val proc=builder.redirectErrorStream(true).start()
            val out=StringBuffer()
            try {
                proc.outputStream.close()
                val reader=thread(isDaemon=true,name="Editor project output") {
                    runCatching {
                        proc.inputStream.bufferedReader().use { stream ->
                            val buf=CharArray(4096)
                            while(true) {
                                val n=stream.read(buf)
                                if(n<0) break
                                if(out.length<16000) out.append(buf,0,minOf(n,16000-out.length))
                            }
                        }
                    }
                }
                if(!proc.waitFor(90,TimeUnit.SECONDS)) return@withContext "Error: Run timed out.\n$out"
                reader.join(1000)
                val code=proc.exitValue()
                (if(code==0) "Exited successfully" else "Error: exit $code")+"\n"+out
            } finally {
                if(proc.isAlive) proc.destroyForcibly()
                proc.inputStream.close()
            }
        }
    }

    fun tools():List<ToolDefinition> = if(run==null) emptyList() else listOf("run_folder","run_file").map { name ->
        ToolDefinition(name,if(name=="run_folder") "Run a project folder using its npm start script or main entry point."
            else "Run a JavaScript, Python or shell file in Editor.",
            JSONObject("""{"type":"object","properties":{"path":{"type":"string"}}}"""),ToolExecutorConfig.Builtin(name))
    }

    private fun kind(tool:ToolDefinition,k:String,prop:JSONObject):String? {
        val explicit=prop.optString("x-prism-path")
        if(explicit=="file" || explicit=="folder") return explicit
        val key=k.lowercase().replace("_","").replace("-","")
        if(key in setOf("directory","dir","folder","cwd","root","folderpath","dirpath","directorypath","workingdirectory","projectpath","workspace","workspacepath","rootpath")) return "folder"
        if(key in setOf("file","filepath","filename")) return "file"
        if(key!="path") return null
        if(tool.executor is ToolExecutorConfig.Builtin) return when(tool.name) {
            "read_file","write_file","run_file" -> "file"
            "list_all_files","mkdir","read_all_files","make_plugin","p2p_host","run_folder" -> "folder"
            else -> null
        }
        return if(Regex("(?i)folder|directory|workspace|project|list.files").containsMatchIn(
                tool.name+" "+tool.description+" "+prop.optString("description"))) "folder" else "file"
    }

    fun bind(tool:ToolDefinition):ToolDefinition {
        val schema=JSONObject(tool.parametersSchema.toString())
        val props=schema.optJSONObject("properties") ?: return tool
        val defaults = mutableSetOf<String>()
        var bound=false
        for(k in props.keys()) {
            val prop=props.optJSONObject(k) ?: continue
            val type=kind(tool,k,prop) ?: continue
            if(prop.optString("type","string")!="string") continue
            if (tool.name != "mkdir" && (if (type == "file") active else directory) != null) defaults.add(k)
            val original = if (tool.executor is ToolExecutorConfig.Builtin) "" else prop.optString("description")
            prop.put("description",original+" Editor $type path. Relative to the workspace. Use an absolute path elsewhere. "+
                if(tool.name=="mkdir") "Supply a new folder name." else "Omit for the current $type.")
            bound=true
        }
        schema.optJSONArray("required")?.let { required ->
            for (i in required.length()-1 downTo 0) if (required.getString(i) in defaults) required.remove(i)
        }
        return if(bound) tool.copy(parametersSchema=schema,editor=this) else tool
    }

    fun resolve(tool:ToolDefinition,args:JSONObject):JSONObject {
        val props=tool.parametersSchema.optJSONObject("properties") ?: return args
        for(k in props.keys()) {
            val prop=props.optJSONObject(k) ?: continue
            val type=kind(tool,k,prop) ?: continue
            if(prop.optString("type","string")!="string" || (args.has(k) && args.opt(k) !is String)) continue
            val raw=args.optString(k).trim()
            val path=when {
                raw.isBlank() && tool.name=="mkdir" -> null
                raw in listOf("","@active","@workspace",".") -> if(type=="file") active else directory
                File(raw).isAbsolute -> File(raw)
                type=="file" && raw==active?.name && folder==null -> active
                else -> directory?.let { File(it,raw) }
            }
            if(path!=null) args.put(k,path.canonicalPath)
            else if(raw.isNotBlank() || tool.name!="mkdir") error("No current $type. Supply an absolute path.")
        }
        return args
    }

    suspend fun execute(tool:ToolDefinition,args:JSONObject):String {
        val path=args.optString("path")
        val file=File(path)
        val current=active!=null && file.canonicalFile==active.canonicalFile
        if(tool.name=="read_file" && current) content?.let { return it.take(16000) }
        if(tool.name=="run_folder" || tool.name=="run_file") {
            if(tool.name=="run_folder" && !file.isDirectory) return "Error: Not a project folder."
            if(tool.name=="run_file" && !file.isFile) return "Error: Not a file."
            val cmd=command(file) ?: return "Error: No supported entry point. Specify a script using run_file."
            val dir=if(file.isDirectory) file else file.parentFile
            return run?.invoke(dir,cmd) ?: "Error: Editor runner unavailable."
        }
        val result=AgenticToolExecutor.execute(tool,args.toString())
        if(!result.startsWith("Error") && tool.name in setOf("write_file","mkdir")) {
            val before=if(current) content else null
            val after=if(tool.name=="write_file") args.optString("content") else null
            if(current) content=after
            changed(file,before,after)
        }
        return result
    }
}
