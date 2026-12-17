package com.prism.launcher.sam

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.ViewGroup
import com.prism.launcher.nora.IosUi
import android.view.View
import android.widget.*
import androidx.lifecycle.lifecycleScope
import com.prism.launcher.PrismBaseActivity
import kotlinx.coroutines.*

private fun Context.heading(title:String) = TextView(this).apply {
    text=title
    textSize=19f
    paint.isFakeBoldText=true
    setTextColor(SamSkin.text(context))
    val inset=IosUi.dp(context,20f)
    setPadding(inset,inset,inset,inset/2)
}

private fun AlertDialog.styleSam() {
    window?.setBackgroundDrawable(IosUi.card(context).background)
    for(id in listOf(AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE)) {
        getButton(id)?.apply {
            isAllCaps=false
            setTextColor(if(id==AlertDialog.BUTTON_NEGATIVE) IosUi.destructive(context) else SamSkin.accent(context))
        }
    }
}

internal fun showSamBrainDialog(ctx:Context) {
    AlertDialog.Builder(ctx).setCustomTitle(ctx.heading("Sam"))
        .setView(ScrollView(ctx).apply { addView(SamBrainView(ctx)) })
        .setPositiveButton("Close",null).show().styleSam()
}

class SamBrainView(context:Context,private val memoriesRow:(()->View)?=null):LinearLayout(context) {
    private val pad=(12*resources.displayMetrics.density).toInt()
    init { orientation=VERTICAL;setPadding(pad,pad,pad,pad);refresh() }
    override fun onAttachedToWindow() { super.onAttachedToWindow();refresh() }
    fun refresh() {
        removeAllViews()
        val theme=IosUi.mode(context)
        background=IosUi.card(context).background
        val inset=IosUi.dp(context,theme.density.page.toFloat())
        setPadding(inset,pad,inset,pad)
        val accent=SamSkin.accent(context)
        val tint=ColorStateList.valueOf(accent)
        var cfg=SamBrain.config
        fun save(c:BrainConfig) { cfg=c;SamBrain.config=c }
        val name=if(cfg.mode==BrainMode.NONE) "SNN or LoRA" else cfg.name
        fun label(s:String)=TextView(context).apply { text=s;textSize=16f;setTextColor(SamSkin.text(context)) }
        addView(label("Brain on top").apply { alpha=if(SamBrain.local) 1f else .45f })
        val modes=listOf(BrainMode.SNN,BrainMode.LORA,BrainMode.NONE)
        addView(Spinner(context,Spinner.MODE_DROPDOWN).apply {
            backgroundTintList=tint
            setPopupBackgroundDrawable(IosUi.card(context).background)
            minimumHeight=pad*4
            adapter=object:ArrayAdapter<BrainMode>(context,android.R.layout.simple_spinner_item,modes) {
                override fun getView(position:Int,convertView:View?,parent:ViewGroup):View =
                    label(modes[position].label).apply {
                        setTextColor(if(SamBrain.local) accent else SamSkin.muted(context))
                        gravity=Gravity.CENTER_VERTICAL
                    }
                override fun getDropDownView(position:Int,convertView:View?,parent:ViewGroup):View =
                    label(modes[position].label).apply {
                        minimumHeight=pad*4
                        gravity=Gravity.CENTER_VERTICAL
                        setPadding(pad,pad,pad,pad)
                        if(modes[position]==cfg.mode) {
                            text="✓  "+text
                            setTextColor(accent)
                        }
                    }
            }
            setSelection(modes.indexOf(cfg.mode))
            isEnabled=SamBrain.local
            alpha=if(isEnabled) 1f else .45f
            onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent:AdapterView<*>?) {}
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {

                    if(modes[position]!=cfg.mode && isEnabled) {
                        save(cfg.copy(mode=modes[position]));post { refresh() }
                    }
                }
            }
        },-1,-2)
        fun checkBox(title:String,value:Boolean,update:(Boolean)->Unit) {
            addView(IosUi.hairline(context))
            addView(CheckBox(context).apply {
                textSize=16f
                minHeight=pad*4
                buttonTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),
                    intArrayOf(accent,SamSkin.muted(context)))
                text=title;setTextColor(SamSkin.text(context));isChecked=value
                isEnabled=cfg.enabled;alpha=if(isEnabled) 1f else .45f
                setOnCheckedChangeListener { _,checked -> update(checked) }
            },-1,-2)
        }
        checkBox("Use same parameter count for "+name+" as local model",cfg.scaled) { save(cfg.copy(scaled=it)) }
        checkBox("Sandwich local model between "+name,cfg.sandwich) { save(cfg.copy(sandwich=it)) }
        addView(IosUi.hairline(context))
        val target=label("Consolidation target · "+cfg.target+"%")
        target.alpha=if(cfg.enabled) 1f else .45f
        addView(target)
        addView(SeekBar(context).apply {
            progressTintList=tint
            thumbTintList=tint
            progressBackgroundTintList=ColorStateList.valueOf(SamSkin.divider(context))
            alpha=target.alpha
            max=20;progress=cfg.target/5;isEnabled=cfg.enabled
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar:SeekBar,v:Int,user:Boolean) {
                    if(user) { save(cfg.copy(target=v*5));target.text="Consolidation target · "+cfg.target+"%" }
                }
                override fun onStartTrackingTouch(bar:SeekBar) {}
                override fun onStopTrackingTouch(bar:SeekBar) {}
            })
        },-1,-2)
        if(cfg.enabled) addView(IosUi.sectionFooter(context,"Local GGUF only. Sam saves prompts and replies on this device. Scaling uses sparse storage. Confidence does not verify facts."))
        if(memoriesRow!=null && cfg.enabled) {
            addView(IosUi.hairline(context))
            addView(memoriesRow().apply {
                setOnClickListener { context.startActivity(Intent(context,SamMemoriesActivity::class.java)) }
            },-1,-2)
        }
    }
}

class SamMemoriesActivity:PrismBaseActivity() {
    private val store by lazy { SamBrain.store() }
    private val list by lazy { ListView(this) }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        title="Sam · Memories"
        SamSkin.applyWindow(window,this)
        val ctx=this
        val inset=IosUi.dp(ctx,IosUi.mode(ctx).density.page.toFloat())
        setContentView(LinearLayout(ctx).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(SamSkin.background(ctx))
            setPadding(inset,inset,inset,inset)
            addView(LinearLayout(ctx).apply {
                gravity=Gravity.CENTER_VERTICAL
                addView(IosUi.tintedButton(ctx,"Sam").apply {
                    setPadding(inset,inset/2,inset,inset/2)
                    setOnClickListener { finish() }
                })
                addView(ctx.heading("Memories"))
            })
            addView(list,LinearLayout.LayoutParams(-1,0,1f).apply { topMargin=inset })
        })
        list.background=IosUi.card(ctx).background
        list.divider=android.graphics.drawable.ColorDrawable(SamSkin.divider(ctx))
        list.dividerHeight=1
        reload()
    }
    private fun reload(action:()->Unit={}) {
        lifecycleScope.launch {
            try {
                val rows=withContext(Dispatchers.IO) { action();store.list().asReversed() }
                list.adapter=object:ArrayAdapter<String>(this@SamMemoriesActivity,android.R.layout.simple_list_item_1,
                    if(rows.isEmpty()) listOf("No saved replies for this model.") else rows.map { it.answer }) {
                    override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup):View =
                        TextView(context).apply {
                            text=getItem(position)
                            textSize=16f
                            setTextColor(if(rows.isEmpty()) SamSkin.muted(context) else SamSkin.text(context))
                            val inset=IosUi.dp(context,16f)
                            setPadding(inset,inset,inset,inset)
                            maxLines=4
                            ellipsize=android.text.TextUtils.TruncateAt.END
                        }
                }
                list.setOnItemClickListener { _,_,i,_ -> rows.getOrNull(i)?.let { detail(it) } }
            } catch(e:Exception) { Toast.makeText(this@SamMemoriesActivity,e.message,Toast.LENGTH_LONG).show() }
        }
    }
    private fun detail(r:BrainMemory) {
        val ctx=this
        val inset=IosUi.dp(ctx,20f)
        val box=LinearLayout(ctx).apply { orientation=LinearLayout.VERTICAL;setPadding(inset,0,inset,inset) }
        fun field(title:String,value:String)=EditText(ctx).apply {
            hint=title
            setText(value)
            background=IosUi.fieldBackground(ctx)
            setTextColor(SamSkin.text(ctx))
            setHintTextColor(SamSkin.muted(ctx))
            setPadding(inset/2,inset/2,inset/2,inset/2)
        }
        val q=field("Prompt",r.prompt)
        val a=field("Response",r.answer)
        fun contents(edit:Boolean) {
            box.removeAllViews()
            for(input in listOf(q,a)) {
                box.addView(IosUi.sectionHeader(ctx,input.hint.toString()))
                box.addView(if(edit) input else TextView(ctx).apply {
                    text=input.text.toString()
                    textSize=16f
                    setTextColor(SamSkin.text(ctx))
                    setTextIsSelectable(true)
                },-1,-2)
            }
        }
        contents(false)
        val dialog=AlertDialog.Builder(ctx).setCustomTitle(ctx.heading("Memory")).setView(ScrollView(ctx).apply { addView(box) })
            .setNeutralButton("Edit",null).setNegativeButton("Delete") { _,_ -> reload { check(store.change(r.id,delete=true)) } }
            .setPositiveButton("Close",null).show()
        dialog.styleSam()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
            setOnClickListener {
                contents(true);text="Save"
                setOnClickListener {
                    if(q.text.isNotBlank() && a.text.isNotBlank()) {
                        val prompt=q.text.toString()
                        val reply=a.text.toString()
                        reload { check(store.change(r.id,prompt,reply)) }
                        dialog.dismiss()
                    }
                }
            }
        }
    }
}
