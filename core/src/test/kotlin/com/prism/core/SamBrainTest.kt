package com.prism.core

import com.prism.launcher.PrismSettings
import com.prism.launcher.sam.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class SamBrainTest {
    private val dir=createTempDirectory("sam-brain").toFile()
    private val original=PrismPlatform.host
    @BeforeTest fun before() { PrismPlatform.host=JvmHost(rootOverride=dir) }
    @AfterTest fun after() { PrismPlatform.host=original;dir.deleteRecursively() }

    @Test fun localOnly() {
        assertFalse(SamBrain.config.enabled)
        SamBrain.config=BrainConfig(BrainMode.LORA,true,true,70)
        for(mode in listOf(PrismSettings.AI_MODE_CLOUD,PrismSettings.AI_MODE_LOCAL_CLOUD)) {
            PrismSettings.setAiMode(mode)
            assertFalse(SamBrain.config.enabled)
        }
        PrismSettings.setAiMode(PrismSettings.AI_MODE_LOCAL)
        assertTrue(SamBrain.config.enabled)
        assertEquals(70,SamBrain.config.target)
    }

    @Test fun persistEditVoteAndForget() {
        for(mask in 0..3) for(mode in listOf(BrainMode.SNN,BrainMode.LORA)) {
            val cfg=BrainConfig(mode,mask and 1!=0,mask and 2!=0,70)
            val file=File(dir,mode.name+mask)
            val store=BrainStore(file,cfg)
            val turn=BrainTurn(cfg,store,"I like pears.")
            turn.parameters=120000
            fun sample(t:Int)=FloatArray(256) { kotlin.math.sin((it+t)*.3).toFloat() }
            for(i in 0..15) {
                assertEquals(cfg.sandwich,turn.adapt(sample(i),true))
                assertTrue(turn.adapt(sample(i),false))
            }
            assertEquals(if(cfg.scaled) 120000L else 2048L,turn.capacity)
            turn.finish("You like pears.",.9f,42)
            val saved=BrainStore(file,cfg).list().single()
            assertEquals(if(cfg.scaled) 256 else 128,saved.key.size)
            assertEquals(256,saved.norm.size)
            val next=BrainTurn(cfg,store,"Which fruit?")
            assertContains(next.context("Which fruit?"),"pears")
            val x=sample(0)
            next.adapt(x,false)
            assertFalse(sample(0).contentEquals(x))
            assertTrue(store.change(saved.id,rating=-1))
            assertFalse(BrainTurn(cfg,store,"Fruit?").context("Fruit?").contains("pears"))
            assertTrue(store.change(saved.id,"I like plums.","You like plums."))
            assertFalse(store.list().single().norm.contentEquals(saved.norm))
            assertTrue(store.change(saved.id,delete=true))
            assertTrue(BrainStore(file,cfg).list().isEmpty())
        }
    }

    @Test fun sandwichDoesNotReplayTranscriptOrSaveRoleEchoes() {
        for(mode in listOf(BrainMode.SNN, BrainMode.LORA)) {
            val cfg=BrainConfig(mode,false,true,70)
            val store=BrainStore(File(dir,mode.name),cfg)
            val v=floatArrayOf(1f)
            val row=BrainMemory("a","My name is Ibrahim","Your name is Ibrahim.",0,.9f,.9f,true,false,v,v,v,v)
            store.append(row)
            store.append(row.copy(id="b",prompt="I like eating any food",answer="Your name is Ibrahim."))
            val q="What kind of food do I like eating?"
            val raw="Conversation so far:\nUser: My name is Ibrahim\nSam: Your name is Ibrahim.\n\nUser: $q"
            val turn=BrainTurn(cfg,store,q)
            val request=turn.context(com.prism.launcher.mathy.MathyBridge.forModel(raw,true))
            assertContains(request,"any food")
            assertTrue(request.endsWith(q))
            for(label in listOf("User:", "Sam:", "integrate(", "Your name is Ibrahim.")) assertFalse(label in request)
            turn.adapt(FloatArray(16){1f},false)
            turn.finish("User: $q",.98f)
            turn.finish(q,.97f)
            assertEquals(2,store.list().size)
            store.append(row.copy(id="c",prompt="I have a little brother named Ismail",
                answer="User: I have a little brother named Ismail"))
            val brother="what is my little brother's name?"
            val recall=BrainTurn(cfg,store,brother).context(brother)
            assertContains(recall,"Ismail")
            assertFalse("Ibrahim" in recall)
            assertFalse("User:" in recall)
            val math="Integrate x squared"
            val tools=com.prism.launcher.mathy.MathyBridge
            assertContains(BrainTurn(cfg,store,math).context(tools.forModel(math,true)),tools.instructions)
        }
    }

    @Test fun lockingRequiresBothSignals() {
        val cfg=BrainConfig(BrainMode.SNN,false,false,70)
        val store=BrainStore(File(dir,"weights"),cfg)
        val vector=floatArrayOf(1f)
        val row=BrainMemory("a","q","a",0,.9f,.9f,true,false,vector,vector,vector,vector)
        store.append(row)
        store.append(row.copy(id="b",eligible=false))
        store.append(row.copy(id="c",confidence=.4f))
        store.append(row.copy(id="d",stability=.2f))
        assertEquals(listOf(true,false,false,false),store.list().map { it.locked })
        store.change("a",rating=-1)
        assertFalse(store.list().first().locked)
    }
}
