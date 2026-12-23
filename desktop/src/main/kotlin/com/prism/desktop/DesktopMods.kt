package com.prism.desktop

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismMods
import java.io.File
import java.net.URLClassLoader
import java.security.MessageDigest
import java.util.function.BiFunction
import java.util.jar.JarFile
import java.util.Properties

object DesktopMods {
    data class Item(val entry:PrismMods.Entry,val jar:File,val icon:String)
    fun directory()=File(PrismPlatform.host.dataDir(),"mods")
    private fun digest(file:File):String {
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf=ByteArray(65536)
            while(true) {
                val n=input.read(buf)
                if(n<0) break
                hash.update(buf,0,n)
            }
        }
        return java.util.Base64.getEncoder().encodeToString(hash.digest())
    }

    @Suppress("UNCHECKED_CAST")
    fun inspect(file:File):Item {
        val props=Properties()
        val revision=digest(file)
        JarFile(file).use { archive ->
            require(archive.manifest?.mainAttributes?.getValue("Class-Path")==null) { "Use a self-contained mod JAR" }
            val xml=requireNotNull(archive.getJarEntry("META-INF/prism-mod.xml")) { "Missing META-INF/prism-mod.xml" }
            require(xml.size in 1..65536)
            archive.getInputStream(xml).use { props.loadFromXML(it) }
        }
        val id=requireNotNull(props.getProperty("id"))
        require(id.matches(Regex("[A-Za-z0-9_.-]{1,160}")))
        val label=requireNotNull(props.getProperty("name"))
        require(label.isNotBlank() && label.length<=120)
        val cls=requireNotNull(props.getProperty("class"))
        return Item(PrismMods.Entry(id,label,revision) {
            // Load a verified snapshot, so updates cannot change classes under an active mod.
            val snapshot=File.createTempFile("prism-mod-",".jar")
            snapshot.deleteOnExit()
            file.copyTo(snapshot,overwrite=true)
            require(digest(snapshot)==revision) { "Mod changed. Refresh before enabling." }
            val loader=URLClassLoader(arrayOf(snapshot.toURI().toURL()),DesktopMods::class.java.classLoader)
            try {
                val type=loader.loadClass(cls)
                require(type.classLoader===loader && BiFunction::class.java.isAssignableFrom(type))
                val impl=type.getDeclaredConstructor().newInstance() as BiFunction<String,Any,Any?>
                object:BiFunction<String,Any,Any?>,AutoCloseable {
                    override fun apply(event:String,value:Any)=impl.apply(event,value)
                    override fun close() {
                        try { (impl as? AutoCloseable)?.close() }
                        finally { loader.close(); snapshot.delete() }
                    }
                }
            } catch (t:Throwable) {
                loader.close()
                snapshot.delete()
                throw t
            }
        },file,props.getProperty("icon","extension"))
    }

    fun discover(dir:File=directory()):List<Item> = dir.listFiles().orEmpty()
        .filter { it.isFile && it.extension.equals("jar",true) }
        .mapNotNull { file -> runCatching { inspect(file) }.onFailure {
            PrismPlatform.log.warn("Mods","Could not read "+file.name+": "+it.message)
        }.getOrNull() }.sortedBy { it.entry.name.lowercase() }

    fun refresh():List<Item> = discover().also { items ->
        PrismMods.reconcile(items.map { it.entry },PrismPlatform.host)
    }

    fun install(file:File) {
        val mod=inspect(file)
        val destination=File(directory().apply { mkdirs() },mod.entry.id+".jar")
        require(discover().none { it.entry.id==mod.entry.id }) { "A mod with that ID is already installed." }
        file.copyTo(destination,overwrite=false)
    }
}
