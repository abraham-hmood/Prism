package com.prism.launcher.sam

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.messaging.GgufInferenceService
import java.io.*
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.*

enum class BrainMode(val label:String) { NONE("None"), SNN("Spiking neural network"), LORA("LoRA") }
data class BrainConfig(val mode:BrainMode, val scaled:Boolean, val sandwich:Boolean, val target:Int) {
    val name get() = if(mode==BrainMode.LORA) "LoRA" else "SNN"
    val enabled get() = SamBrain.local && mode!=BrainMode.NONE
}
data class BrainMemory(val id:String, val prompt:String, val answer:String, val rating:Int,
    val confidence:Float, val stability:Float, val eligible:Boolean, val locked:Boolean,
    val key:FloatArray, val value:FloatArray, val trace:FloatArray, val norm:FloatArray, val head:FloatArray=floatArrayOf()) {
    val reward get() = when(rating) { 1 -> 1f; -1 -> 0f; else -> confidence }
}
object SamBrain {
    val local get() = PrismSettings.getAiMode()==PrismSettings.AI_MODE_LOCAL
    private val prefs get() = PrismPlatform.host.prefs("prism_sam")
    var config:BrainConfig
        get() = prefs.let { p -> BrainConfig(
            BrainMode.entries.firstOrNull { it.name==p.getString("brain","NONE") } ?: BrainMode.NONE,
            p.getBoolean("brainScaled",false),p.getBoolean("brainSandwich",false),
            p.getInt("brainTarget",70).coerceIn(0,100)) }
        set(v) { prefs.edit().putString("brain",v.mode.name).putBoolean("brainScaled",v.scaled)
            .putBoolean("brainSandwich",v.sandwich).putInt("brainTarget",v.target.coerceIn(0,100)/5*5).apply() }

    fun store(path:String=PrismSettings.getLocalAiModelPath(), cfg:BrainConfig=config):BrainStore {
        val model=File(path)
        val identity=listOf(model.absolutePath,model.length(),model.lastModified()).joinToString("\n")
        val hash=MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        return BrainStore(File(PrismPlatform.host.dataDir(),"sam-brain/"+hash+"/"+cfg.mode+".bin"),cfg,model)
    }
    fun rate(answer:String,up:Boolean):Boolean = rate(answer,up,null)
    fun rate(answer:String,up:Boolean,stamp:Long?):Boolean {
        if(!config.enabled) return false
        val db=store()
        val row=db.list().lastOrNull { if(stamp==null) it.answer==answer else it.id=="sam-"+stamp && it.answer.trim()==answer.trim() } ?: return false
        return db.change(row.id,rating=if(up) 1 else -1)
    }
}
private fun DataInputStream.string()=ByteArray(readInt().also { require(it in 0..16777216) })
    .also { readFully(it) }.toString(Charsets.UTF_8)
private fun DataOutputStream.string(s:String)=s.toByteArray().let { writeInt(it.size);write(it) }
private fun DataInputStream.vector()=FloatArray(readInt().also { require(it in 1..131072) }) { readFloat() }

// One atomic checkpoint of additive contributions. Removing a row also
// removes its factors and final-normalization delta from the next decode.
class BrainStore(private val file:File,private val cfg:BrainConfig,private val source:File?=null) {
    private val copy=File(file.parentFile,file.nameWithoutExtension+".gguf")
    private val touched=File(file.parentFile,file.name+".tokens")
    private val dirty=File(file.parentFile,file.name+".pending")
    fun activeModel():String {
        val base=requireNotNull(source)
        if(!base.isFile) return base.path
        if(dirty.exists()) try { applyWeights(list()) } catch(_:IOException) { return base.path }
        return if(copy.isFile && !dirty.exists()) copy.absolutePath else base.path
    }

    // The output projection is shared by every prompt. Applying every saved
    // token delta at once lets an unrelated answer win the first token.
    // Use only the most recent matching association during decoding. Leave
    // the recovery marker until the normal checkpoint write restores the file.
    internal fun modelForTurn(question:String):String = synchronized(GgufInferenceService) {
        val base=requireNotNull(source)
        val rows=list()
        if(!touched.exists() && rows.none { it.head.isNotEmpty() }) return activeModel()
        val match=rows.lastOrNull { it.prompt.trim().equals(question.trim(),true) }
        val selected=match?.takeIf { it.usableAnswer() && (it.rating!=0 ||
            rows.none { other -> other.prompt!=it.prompt && other.answer==it.answer }) }
        try {
            dirty.createNewFile()
            if(applyWeights(rows,listOfNotNull(selected)) && copy.isFile) copy.absolutePath else base.path
        } catch(_:IOException) { base.path }
    }

    // Rebuild from the immutable source rather than rounding a succession of
    // updates. A pending marker makes an interrupted write replayable.
    private fun applyWeights(rows:List<BrainMemory>, scoped:List<BrainMemory>?=null):Boolean {
        val base=source ?: return false
        val engine=GgufInferenceService
        if(!engine.isAvailable()) return false
        engine.unload(copy.absolutePath)
        if(rows.isEmpty()) {
            if(!copy.exists() || copy.delete()) { dirty.delete();touched.delete() }
            return false
        }
        val n=rows.first().norm.size
        val offset=engine.nativeNormOffset(base.absolutePath,n)
        if(offset<0 || offset>base.length()-4L*n) return false
        val bytes=ByteArray(n*4)
        RandomAccessFile(base,"r").use { it.seek(offset);it.readFully(bytes) }
        val weights=java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val gain=normGain(rows.filter { it.usableAnswer() || it.rating<0 },n)
        for(i in gain.indices) weights.put(i,weights[i]*(1f+gain[i].coerceIn(-.03f,.03f)))
        if(copy.length()!=base.length()) {
            val staging=File(file.parentFile,copy.name+".part")
            try {
                base.copyTo(staging,overwrite=true,bufferSize=1024*1024)
                check(staging.length()==base.length())
                java.nio.file.Files.move(staging.toPath(),copy.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally { staging.delete() }
        }
        RandomAccessFile(copy,"rw").use { output ->
            output.seek(offset);output.write(bytes)
            if(rows.any { it.head.isNotEmpty() } || touched.exists()) {
                engine.nativeHeadLayout(base.absolutePath,n)?.let { layout ->
                    applyHead(scoped ?: rows.filter { it.usableAnswer() },base,output,n,layout)
                } ?: return false
            }
            output.fd.sync()
        }
        if(scoped==null) dirty.delete()
        return true
    }

    private fun applyHead(rows:List<BrainMemory>,base:File,output:RandomAccessFile,n:Int,layout:LongArray) {
        val (start,size,count,format)=layout
        require(size in 1..4L*n && start>=0 && count in 1..1000000 && start+count*size<=base.length())
        val changes=mutableMapOf<Int,FloatArray>()
        for(r in rows) {
            if(r.head.isEmpty() || r.head.size%(n+1)!=0) continue
            val strength=when(r.rating) { -1 -> -.35f; 1 -> 1.1f; else -> 1f }
            for(pos in r.head.indices step n+1) {
                val token=r.head[pos].toInt()
                require(token>=0 && token<count)
                val delta=changes.getOrPut(token) { FloatArray(n) }
                for(i in delta.indices) delta[i]+=strength*r.head[pos+1+i]
            }
        }
        // Keep the old token ids until every affected row has been restored.
        // This also covers a crash between the checkpoint and model writes.
        val previous=if(touched.exists()) touched.readLines().mapNotNull { it.toIntOrNull() } else emptyList()
        val ids=(previous+changes.keys).toSortedSet()
        if(ids.size>previous.size) {
            val tmp=File(touched.parentFile,touched.name+".tmp")
            tmp.writeText(ids.joinToString("\n"))
            java.nio.file.Files.move(tmp.toPath(),touched.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        val bytes=ByteArray(size.toInt())
        RandomAccessFile(base,"r").use { original ->
            for(token in ids) {
                require(token>=0 && token<count)
                val offset=start+token*size
                original.seek(offset);original.readFully(bytes)
                changes[token]?.let { GgufInferenceService.nativeAdjustRow(bytes,it,format.toInt()) }
                output.seek(offset);output.write(bytes)
            }
        }
    }

    fun list():List<BrainMemory> = synchronized(SamBrain) {
        if(!file.exists()) return emptyList()
        DataInputStream(file.inputStream().buffered()).use { input ->
            with(input) {
                val version=readInt()
                require(version in 0x53414d01..0x53414d02)
                List(readInt().also { require(it in 0..1000000) }) {
                    BrainMemory(readUTF(),string(),string(),readInt(),readFloat(),readFloat(),readBoolean(),
                        readBoolean(),vector(),vector(),vector(),vector(),
                        if(version==0x53414d01) floatArrayOf() else
                            FloatArray(readInt().also { require(it in 0..2200000) }) { readFloat() })
                }
            }
        }
    }
    private fun write(rows:List<BrainMemory>) {
        file.parentFile!!.mkdirs()
        val tmp=File(file.parentFile,file.name+".tmp")
        try {
            FileOutputStream(tmp).use { raw ->
                with(DataOutputStream(raw.buffered())) {
                    writeInt(0x53414d02);writeInt(rows.size)
                    for(r in rows) {
                        writeUTF(r.id);string(r.prompt);string(r.answer);writeInt(r.rating)
                        writeFloat(r.confidence);writeFloat(r.stability);writeBoolean(r.eligible);writeBoolean(r.locked)
                        for(v in listOf(r.key,r.value,r.trace,r.norm,r.head)) { writeInt(v.size);v.forEach(::writeFloat) }
                    }
                    flush();raw.fd.sync()
                }
            }
            if(source!=null) dirty.createNewFile()
            java.nio.file.Files.move(tmp.toPath(),file.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            try { applyWeights(rows) } catch(e:IOException) {
                PrismPlatform.log.warn("SamBrain","Using normalization overlay: "+e.message)
            }
        } finally { tmp.delete() }
    }
    private fun consolidate(r:BrainMemory)=r.copy(locked=r.eligible && r.reward>=.7f &&
        r.stability>=.7f && .7f*r.reward+.3f*r.stability>=cfg.target/100f)

    fun append(row:BrainMemory)=synchronized(GgufInferenceService) { write(list()+consolidate(row)) }
    fun change(id:String,prompt:String?=null,answer:String?=null,rating:Int?=null,delete:Boolean=false):Boolean =
        synchronized(GgufInferenceService) {
            val rows=list().toMutableList()
            val i=rows.indexOfFirst { it.id==id }
            if(i<0) return false
            val old=rows[i]
            if(delete) rows.removeAt(i)
            else {
                val q=prompt?.trim() ?: old.prompt
                val a=answer?.trim() ?: old.answer
                require(q.isNotBlank() && a.isNotBlank())
                val edit=q!=old.prompt || a!=old.answer
                val vote=rating ?: if(edit) 1 else old.rating
                require(vote in -1..1)
                rows[i]=consolidate(old.copy(prompt=q,answer=a,rating=vote,
                    key=if(q!=old.prompt) project(q,old.key.size) else old.key,
                    value=if(a!=old.answer) project(a,old.value.size) else old.value,
                    trace=if(edit) project(q+"\n"+a,old.trace.size) else old.trace,
                    head=if(source!=null && (edit || old.head.isEmpty() && rating!=null))
                        GgufInferenceService.headEdit(source.absolutePath,q,a) else old.head,
                    norm=if(edit) project(a+"\n"+q,old.norm.size) else old.norm))
            }
            write(rows)
            true
        }
}
private fun project(text:String,n:Int):FloatArray {
    val v=FloatArray(n)
    for(word in text.lowercase().split(Regex("\\s+"))) {
        val hash=word.hashCode()
        v[(hash and Int.MAX_VALUE)%n]+=if(hash<0) -1f else 1f
    }
    return v.unit()
}
private fun FloatArray.unit():FloatArray {
    val length=sqrt(fold(1e-12f) { a,b -> a+b*b })
    return FloatArray(size) { this[it]/length }
}
private fun dot(a:FloatArray,b:FloatArray):Float {
    var sum=0f
    for(i in a.indices) sum+=a[i]*b[i]
    return sum
}

private fun normGain(rows:List<BrainMemory>,width:Int):FloatArray {
    val gain=FloatArray(width)
    for(r in rows) if(r.norm.size==width) {
        val scale=if(r.rating<0) -.003f else .002f*r.reward
        for(i in gain.indices) gain[i]+=scale*r.norm[i]
    }
    return gain
}

private val speakerEcho=Regex("(?i)^\\s*(user|assistant|sam)\\s*:")
private fun BrainMemory.usableAnswer()= !speakerEcho.containsMatchIn(answer) &&
    !prompt.trim().equals(answer.trim(),ignoreCase=true)

class BrainTurn(val cfg:BrainConfig,private val db:BrainStore,private val question:String,
                private val applied:Boolean=false) {
    var parameters=0L
    // A prior echo is unusable as an answer, but its user statement can
    // still contain a valid fact. Keep the original checkpoint editable.
    private val saved=db.list()
    private val rows=saved.filter { it.usableAnswer() || it.rating<0 }
    private val terms=Regex("[\\p{L}\\p{N}]+")
    private fun words(s:String)=terms.findAll(s.lowercase()).map { it.value }.filter { it.length>2 }.toSet()
    private val query=words(question)-setOf("what","the","why","how","and","are","does","which","can","you","for","that")
    private val relevant=rows.asReversed().sortedByDescending { row ->
        words(row.prompt+" "+row.answer).count { it in query }*3 + row.rating + if(row.locked) 1 else 0
    }
    val factual=question.trimStart().startsWith("why ",ignoreCase=true)
    private val acknowledgment=Regex("(?i)\\backnowledge[.!]?\\s*$").containsMatchIn(question) && '?' !in question
    private val statement=Regex("(?i)^\\s*(my (?:name|favorite|favourite)\\b|i (?:like|love|prefer|enjoy)\\b|i have .+\\bnamed\\b)").containsMatchIn(question) &&
        '?' !in question && '\n' !in question && question.trimEnd('.').none { it in ".!;" }
    val deterministic=statement || acknowledgment || factual || Regex("(?i)^(what|where|when|who|which|how many|how much)\\b").containsMatchIn(question.trimStart())
    fun requests(prompt:String):List<String> {
        val at=prompt.lastIndexOf(question)
        if(!factual || at<0 || question.contains('\n')) return listOf(context(prompt))
        val parts=question.split(Regex("(?i)\\s+and\\s+(?=why\\s+)"),limit=3)
        if(parts.size<2) return listOf(context(prompt))
        return parts.map {
            val part=it.trim().removeSuffix("?").replaceFirstChar { c -> c.uppercase() }+"?"
            context(prompt.replaceRange(at,at+question.length,part),part)
        }
    }

    fun context(prompt:String):String=context(prompt,question)

    private fun context(prompt:String,current:String):String {
        val mathy=com.prism.launcher.mathy.MathyBridge.instructions+"\n\n"
        val prefix=prompt.removeSuffix(current).replace(mathy,"").removeSuffix("User: ").trim()
        val math=Regex("(?i)\\b(integrate|differentiate|calculate|solve|mathy|derivative|integral|equation)\\b|\\d\\s*[-+*/^=]").containsMatchIn(current)
        if((statement || acknowledgment) && !math)
            return "Acknowledge the following statement in second person. Address the speaker as you. Reply directly without speaker labels.\n$current"

        val personal=Regex("(?i)\\b(my|me|am I|do I)\\b").containsMatchIn(current)
        val facts=saved.asReversed().filter { it.rating>=0 && '?' !in it.prompt &&
            Regex("(?i)\\b(my|me|I)\\b").containsMatchIn(it.prompt) }.sortedByDescending { row -> words(row.prompt).count { it in query } }
        // A shared generic term ("name") should not outrank the subject
        // ("little brother"). Include complementary facts for compound queries.
        val matchedFacts=facts.filter { row -> words(row.prompt).any(query::contains) }
        val best=matchedFacts.firstOrNull()?.let { words(it.prompt).intersect(query).size } ?: 0
        val compound=Regex("(?i)\\b(and|also|or)\\b|,").containsMatchIn(current)
        val context=when {
            personal && matchedFacts.isNotEmpty() -> if(compound) matchedFacts else
                matchedFacts.filter { words(it.prompt).intersect(query).size==best }
            personal && facts.isNotEmpty() -> facts
            facts.isNotEmpty() && query.size<=1 && relevant.none { words(it.prompt).any(query::contains) } -> facts.take(1)
            else -> relevant.filter { it.rating>=0 && words(it.prompt).any(query::contains) }
        }
        val instruction=if(factual) "Give an accurate answer with no speculation. Use one short sentence per part. Keep only the fundamental cause for explanations and omit tangents. Use you for the user."
            else "Answer the latest request directly. Address the user as you. Do not repeat the question or write speaker labels."
        return buildString {
            if(math && mathy in prompt) append(mathy)
            appendLine(instruction)
            // Don't replay a second role-labelled transcript inside the native chat template.
            val prior=prefix.substringAfter("Conversation so far:\n",prefix)
            val history=prior.lineSequence().filterNot { it.startsWith("Sam: User:",true) }
                .map { it.removePrefix("User: ").removePrefix("Sam: ") }.filter { it.isNotBlank() }.toList()
            val notes=linkedSetOf<String>()
            for(m in context.take(5)) {
                if(!m.prompt.trim().equals(current.trim(),true)) notes.add(m.prompt.take(240))
                if(m.rating>0 && m.usableAnswer() && !(personal && facts.isNotEmpty())) notes.add(m.answer.take(240))
            }
            if(!personal || facts.isEmpty()) {
                if("Conversation so far:\n" in prefix) prefix.substringBefore("Conversation so far:\n").trim().takeIf { it.isNotEmpty() }?.let(notes::add)
                if(!deterministic || context.isEmpty() || Regex("(?i)\\b(earlier|previous|before|asked|that|it|they)\\b").containsMatchIn(current))
                    notes.addAll(history.takeLast(10))
            }
            if(notes.isNotEmpty()) {
                if(personal && facts.isNotEmpty()) {
                    notes.forEach { appendLine("Earlier message from the user: $it") }
                    appendLine("Current user request:")
                } else {
                    appendLine("Earlier conversation (background only):")
                    notes.forEach { appendLine("- $it") }
                    appendLine("Latest request:")
                }
            }
            append(current)
        }
    }
    private class Dynamics(n:Int) {
        val voltage=FloatArray(n)
        val pre=FloatArray(n)
        val post=FloatArray(n)
        val eligibility=FloatArray(n)
        val rates=ArrayDeque<Float>()
        val errors=ArrayDeque<Float>()
        var previous=FloatArray(n)
    }
    private lateinit var top:Dynamics
    private lateinit var bottom:Dynamics
    private lateinit var key:FloatArray
    private lateinit var sum:FloatArray
    private lateinit var gain:FloatArray
    private lateinit var bank:List<BrainMemory>
    private lateinit var diagonal:FloatArray
    var capacity=0L
        private set
    var outputs=0
    var inputs=0
    private val threshold=.45f+.45f*(1f-(rows.lastOrNull()?.reward ?: .7f))
    private fun init(width:Int) {
        val n=if(cfg.scaled) width else min(128,width)
        top=Dynamics(n);bottom=Dynamics(n);sum=FloatArray(n);gain=FloatArray(width)
        // Sparse rank slots. Unwritten factors are zero. Both sides share weights.
        val budget=if(cfg.scaled && parameters>=2L*n) parameters else 16L*n
        val slots=budget/(2L*n)
        // Complete the exact logical shape when the GGUF count is not a
        // multiple of two rank vectors. These residual gates share the same
        // checkpoint as the sparse columns, including on the input side.
        diagonal=FloatArray((budget%(2L*n)).toInt())
        capacity=slots*(2L*n)+diagonal.size
        bank=relevant.filter { it.key.size==n }.sortedByDescending { it.locked }.take(slots.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        for(r in bank) for(i in diagonal.indices) {
            diagonal[i]+=(if(r.rating<0) -1f else r.reward)*if(i<n) r.value[i] else r.key[i-n]
        }
        if(!applied) gain=normGain(rows,width)
    }
    // Called by ggml after embedding lookup and immediately before the LM head.
    fun adapt(x:FloatArray,input:Boolean):Boolean {
        if(input && !cfg.sandwich) return false
        if(!::top.isInitialized) init(x.size)
        if(x.size!=gain.size) return false
        val d=if(input) bottom else top
        val n=sum.size
        val h=FloatArray(n)
        var power=0f
        for(i in x.indices) { h[i%n]+=x[i];power+=x[i]*x[i] }
        val scale=sqrt(power/x.size+1e-12f)
        val u=h.unit()
        if(input) inputs++ else {
            if(outputs++==0) key=u
            for(i in sum.indices) sum[i]+=u[i]
        }
        val residual=FloatArray(n)
        for(r in bank) {
            // B(Ah) with one key/value column per online association.
            val strength=if(r.rating<0) -1f else r.reward
            val activation=dot(u,r.key)*strength
            val v=if(cfg.mode==BrainMode.SNN) r.trace else r.value
            for(i in residual.indices) residual[i]+=activation*v[i]
        }
        for(i in diagonal.indices) {
            val k=i%n
            residual[k]+=diagonal[i].coerceIn(-1f,1f)*if(i<n) u[k] else d.previous[k]
        }
        val widthScale=sqrt(n.toFloat())
        if(cfg.mode==BrainMode.SNN) {
            var spikes=0
            var predictionError=0f
            for(i in 0 until n) {
                val pre=if(u[i]*widthScale>.5f) 1f else 0f
                d.voltage[i]=.78f*d.voltage[i]+.55f*pre+.12f*residual[i].coerceIn(-1f,1f)
                val post=if(d.voltage[i]>=threshold) 1f else 0f
                if(post>0) { spikes++;d.voltage[i]-=threshold }
                val error=abs(u[i]-d.previous[i])
                predictionError+=error
                val utility=abs(d.pre[i]*post-d.post[i]*pre)
                d.eligibility[i]=.92f*d.eligibility[i]+(d.pre[i]*post-d.post[i]*pre)*utility/(1f+error+utility)
                d.pre[i]=.8f*d.pre[i]+pre
                d.post[i]=.8f*d.post[i]+post
                residual[i]=post*(.3f+residual[i])
            }
            d.rates.addLast(spikes.toFloat()/n)
            d.errors.addLast(predictionError/widthScale)
            if(d.rates.size>8) { d.rates.removeFirst();d.errors.removeFirst() }
        }
        d.previous=u
        for(i in x.indices) {
            // This is a reversible diagonal update of the learned RMSNorm scale.
            if(!input) x[i]*=1f+gain[i].coerceIn(-.03f,.03f)
            x[i]+=.012f*scale*(residual[i%n]*widthScale).coerceIn(-1f,1f)
        }
        return true
    }
    fun finish(answer:String,confidence:Float,stamp:Long?=null,edit:()->FloatArray={floatArrayOf()}) {
        if(outputs==0 || answer.isBlank() || answer.startsWith("Error") || answer.startsWith("Local AI Error") ||
            answer.startsWith("Context window full") || answer=="The model returned an empty response.") return
        if(speakerEcho.containsMatchIn(answer) || question.trim().equals(answer.trim(),true)) return
        val repeated=rows.any { it.prompt!=question && it.answer.trim().equals(answer.trim(),true) }
        val rates=top.rates
        val stability=if(rates.isEmpty()) 1f else (1f-rates.map { abs(it-.18f) }.average().toFloat()*2).coerceIn(0f,1f)
        val trace=FloatArray(sum.size) { top.eligibility[it]+bottom.eligibility[it] }.unit()
        val ready=if(cfg.mode==BrainMode.LORA) outputs>=4 else rates.size>=4 &&
            top.errors.average()<1.15 && rates.max()-rates.min()<.18f && trace.any { it!=0f } && rates.average()>.01
        val value=sum.unit()
        val norm=FloatArray(gain.size) { i -> (value[i%value.size]*sqrt(value.size.toFloat())).coerceIn(-1f,1f) }
        db.append(BrainMemory(stamp?.let { "sam-"+it } ?: UUID.randomUUID().toString(),question,answer,0,confidence,stability,ready,false,key,value,trace,norm,
            if(!repeated && confidence>=max(.7f,cfg.target/100f) && question.contains('?') && !answer.contains("\n\n")) edit() else floatArrayOf()))
    }
}
