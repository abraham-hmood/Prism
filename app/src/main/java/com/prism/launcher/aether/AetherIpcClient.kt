package com.prism.launcher.aether

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.prism.launcher.aether.AetherIpcProtocol as Ipc

/**
 * The main-process half of the bridge described in [Ipc]'s doc comment. Binds to [AetherService]
 * (now running in `:aether`), registers a [Messenger] to receive its relayed state, and on
 * receipt calls the SAME [AetherTrainingState]/[AetherChatState] mutator functions the service
 * itself calls -- so `AetherTrainingActivity`'s and the chat UI's existing `.collect{}` code
 * needs zero changes; they are still reading the same objects, just fed by IPC instead of a
 * same-process call.
 *
 * LAZY BIND, EXPLICIT UNBIND. `bind` is meant to be called from a visible Aether screen's
 * `onStart()`, `unbind` from its `onStop()` -- not tied to the whole app's lifetime, since a
 * live Binder connection has a real (if small) cost and nothing needs Aether's state relayed
 * while no Aether screen is on screen. Multiple screens binding/unbinding independently is safe:
 * `bound` only tracks whether THIS client is currently attached, and `bindService`/
 * `unbindService` are individually reference-counted by the platform per (context, connection)
 * pair regardless.
 */
object AetherIpcClient {

    private var remote: Messenger? = null
    private var bound = false

    /**
     * How many screens hold the connection. Reference-counted because they overlap: the call screen
     * starts over the conversation and is shown before the conversation is stopped, so a plain flag
     * let the conversation's unbind cut the call's connection right after the call made it.
     */
    private var users = 0

    private val incomingHandler = Handler(Looper.getMainLooper()) { msg ->
        val b = msg.data
        when (msg.what) {
            Ipc.MSG_TRAINING_LOG -> AetherTrainingState.emitLog(b.getString(Ipc.KEY_LOG_LINE, ""))
            Ipc.MSG_TRAINING_PROGRESS -> AetherTrainingState.publish(
                AetherTrainer.Progress(
                    epoch = b.getInt(Ipc.KEY_P_EPOCH),
                    totalEpochs = b.getInt(Ipc.KEY_P_TOTAL_EPOCHS),
                    sample = b.getInt(Ipc.KEY_P_SAMPLE),
                    totalSamples = b.getInt(Ipc.KEY_P_TOTAL_SAMPLES),
                    caption = b.getString(Ipc.KEY_P_CAPTION, ""),
                    loss = b.getFloat(Ipc.KEY_P_LOSS),
                    phase = b.getString(Ipc.KEY_P_PHASE, "")
                )
            )
            Ipc.MSG_TRAINING_STARTED -> AetherTrainingState.markStarted()
            Ipc.MSG_TRAINING_FINISHED -> AetherTrainingState.markFinished(b.getString(Ipc.KEY_SUMMARY, ""))
            Ipc.MSG_CHAT_BUSY -> AetherChatState.markBusy(b.getString(Ipc.KEY_STATUS, ""))
            Ipc.MSG_CHAT_PROGRESS -> AetherChatState.progress(b.getString(Ipc.KEY_STATUS, ""))
            Ipc.MSG_CHAT_IDLE -> AetherChatState.markIdle()
            Ipc.MSG_CHAT_REVISION_BUMP -> AetherChatState.bumpRevision()
            Ipc.MSG_POSE -> {
                val angles = b.getFloatArray(Ipc.KEY_POSE_ANGLES); val gaze = b.getFloatArray(Ipc.KEY_POSE_GAZE)
                val eyes = b.getFloatArray(Ipc.KEY_POSE_EYES); val face = b.getFloatArray(Ipc.KEY_POSE_FACE)
                if (angles != null && gaze != null && eyes != null && face != null) AetherPoseBus.publish(AetherPoseBus.Pose(angles, gaze, eyes, face))
            }
            Ipc.MSG_LOCOMOTION -> b.getFloatArray(Ipc.KEY_LOCOMOTION)?.takeIf { it.size >= 3 }?.let { v ->
                AetherPoseBus.publishLocomotion(AetherPoseBus.Locomotion(v[0], v[1], v[2] > 0.5f))
            }
            Ipc.MSG_BODY -> b.getFloatArray(Ipc.KEY_BODY)?.takeIf { it.size >= 4 }?.let { v ->
                AetherPoseBus.publishBody(AetherPoseBus.Body(v[0], v[1], v[2], v[3], v.getOrElse(4) { 0f }))
            }
        }
        true
    }

    private val clientMessenger by lazy { Messenger(incomingHandler) }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            remote = Messenger(service)
            bound = true
            try {
                remote?.send(Message.obtain(null, Ipc.MSG_REGISTER_CLIENT).apply { replyTo = clientMessenger })
            } catch (e: RemoteException) {
                // Service died between connect and this send -- onServiceDisconnected will fire.
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remote = null
            bound = false
        }
    }

    fun bind(context: Context) {
        users++
        if (users > 1 || bound) return
        val intent = Intent(context, AetherService::class.java)
        context.applicationContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    /** Sends [what] with [data] to the service; dropped when it is not connected (a frame or two is not worth a queue). */
    fun send(what: Int, data: android.os.Bundle? = null) {
        val target = remote ?: return
        try {
            target.send(Message.obtain(null, what).apply { if (data != null) this.data = data })
        } catch (e: RemoteException) {
            // The service died; onServiceDisconnected will clear it.
        }
    }

    /** Whether the service is connected (so [send] would deliver). */
    fun isConnected(): Boolean = remote != null

    fun unbind(context: Context) {
        if (users > 0) users--
        if (users > 0) return
        if (!bound) {
            // Bound but not yet connected: still release the platform's binding.
            try { context.applicationContext.unbindService(connection) } catch (e: IllegalArgumentException) { }
            return
        }
        try {
            remote?.send(Message.obtain(null, Ipc.MSG_UNREGISTER_CLIENT).apply { replyTo = clientMessenger })
        } catch (e: RemoteException) {
            // Already gone -- nothing to unregister from.
        }
        try {
            context.applicationContext.unbindService(connection)
        } catch (e: IllegalArgumentException) {
            // Not currently bound from the platform's point of view -- already effectively unbound.
        }
        bound = false
        remote = null
    }
}
