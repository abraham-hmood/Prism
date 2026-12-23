package com.prism.launcher

import com.prism.core.KeyValueStore
import com.prism.core.PrismPlatform
import java.util.function.BiFunction

/** Discovery returns metadata and a deferred constructor. Never instantiate an unapproved package. */
object PrismMods {
    data class Entry(val id:String, val name:String, val revision:String,
                     val load:()->BiFunction<String,Any,Any?>)
    private data class Running(val entry:Entry,val instance:BiFunction<String,Any,Any?>,val settings:Set<String>)
    private val store get() = PrismPlatform.host.prefs("prism_mods_v1")
    @Volatile private var active = emptyList<Running>()
    private val invoking = ThreadLocal<Boolean>()
    private val failures = java.util.concurrent.ConcurrentHashMap<String,String>()
    fun error(id:String) = failures[id]
    fun enabled(entry:Entry) = active.any { it.entry.id==entry.id && it.entry.revision==entry.revision }
    private fun key(entry:Entry) = "allow."+entry.id

    @Synchronized fun reconcile(found:List<Entry>, host:Any) {
        val unique = found.groupBy { it.id }.values.mapNotNull { it.singleOrNull() }
        active.filter { running -> unique.none { it.id==running.entry.id && it.revision==running.entry.revision } }
            .forEach { disable(it.entry) }
        store.keys().filter { it.startsWith("allow.") }.forEach { name ->
            val entry = unique.find { key(it)==name }
            if (entry==null || store.getString(name,null)!=entry.revision) store.edit().remove(name).apply()
            else if (!enabled(entry)) enable(entry,host)
        }
    }

    @Synchronized fun enable(entry:Entry, host:Any):Boolean {
        if(enabled(entry)) return true
        active.find { it.entry.id==entry.id }?.let { disable(it.entry) }
        failures.remove(entry.id)
        var instance:BiFunction<String,Any,Any?>?=null
        return try {
            instance=entry.load()
            instance.apply("enable",host)
            // Mods subscribe by key. Never broadcast all preference values to every mod.
            val keys=(instance.apply("settings",emptySet<String>()) as? Set<*>)
                ?.filterIsInstance<String>()?.toSet().orEmpty()
            store.edit().putString(key(entry),entry.revision).apply()
            active=(active+Running(entry,instance,keys)).sortedBy { it.entry.id }
            true
        } catch (t:Throwable) {
            runCatching { (instance as? AutoCloseable)?.close() }
            store.edit().remove(key(entry)).apply()
            failures[entry.id]=t.message ?: t.javaClass.simpleName
            false
        }
    }

    @Synchronized fun disable(entry:Entry) {
        val old=active.find { it.entry.id==entry.id }
        active=active.filterNot { it.entry.id==entry.id }
        store.edit().remove(key(entry)).apply()
        failures.remove(entry.id)
        if(old!=null) {
            runCatching { old.instance.apply("disable",entry.id) }
            runCatching { (old.instance as? AutoCloseable)?.close() }
        }
    }

    fun <T:Any> change(event:String, input:T, accept:(Any)->Boolean):T {
        val mods=active
        if(mods.isEmpty() || invoking.get()==true) return input
        invoking.set(true)
        var result=input
        try {
            val setting=event.takeIf { it.startsWith("setting.") }?.removePrefix("setting.")
            for(mod in mods) {
                if(setting!=null && setting !in mod.settings) continue
                try {
                    val next=mod.instance.apply(event,result) ?: continue
                    @Suppress("UNCHECKED_CAST")
                    if(accept(next)) result=next as T
                } catch (t:Throwable) {
                    failures[mod.entry.id]=t.message ?: t.javaClass.simpleName
                }
            }
        } finally { invoking.remove() }
        return result
    }
    fun notify(event:String, value:Any) { change(event,value) { false } }
    fun route(event:String, value:String) = change(event,value) { it is String && it.isNotBlank() }
    fun samples(event:String, pcm:ShortArray) = change(event,pcm) { it is ShortArray && it.size==pcm.size }

    /** Interpose on reads only. Edits always reach the user's original settings. */
    fun settings(base:KeyValueStore):KeyValueStore {
        if(active.none { it.settings.isNotEmpty() } || invoking.get()==true) return base
        return object:KeyValueStore by base {
            override fun getBoolean(key:String,default:Boolean)=change("setting.$key",base.getBoolean(key,default)){it is Boolean}
            override fun getInt(key:String,default:Int)=change("setting.$key",base.getInt(key,default)){it is Int}
            override fun getLong(key:String,default:Long)=change("setting.$key",base.getLong(key,default)){it is Long}
            override fun getFloat(key:String,default:Float)=change("setting.$key",base.getFloat(key,default)){it is Float && it.isFinite()}
            override fun getString(key:String,default:String?)=base.getString(key,default)?.let { value ->
                change("setting.$key",value){it is String}
            }
            override fun getStringSet(key:String,default:Set<String>)=change("setting.$key",base.getStringSet(key,default).toSet()){
                it is Set<*> && it.all { item -> item is String }
            }
        }
    }
}
