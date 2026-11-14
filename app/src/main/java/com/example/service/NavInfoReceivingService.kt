package com.example.service

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.example.state.RadarAppState
import com.google.android.libraries.mapsplatform.turnbyturn.TurnByTurnManager

/**
 * Bound service registered with Google Navigation SDK's registerServiceForNavUpdates(...)
 * to unpack TurnByTurn NavInfo bundles and feed them into RadarAppState for Android Auto
 * RoutingInfo cards and the Galaxy Fold companion preview.
 */
class NavInfoReceivingService : Service() {

    private var handlerThread: HandlerThread? = null
    private lateinit var incomingMessenger: Messenger
    private lateinit var turnByTurnManager: TurnByTurnManager

    private inner class IncomingNavHandler(looper: Looper) : Handler(looper) {
        override fun handleMessage(msg: Message) {
            if (msg.what == TurnByTurnManager.MSG_NAV_INFO) {
                val navInfo = turnByTurnManager.readNavInfoFromBundle(msg.data)
                RadarAppState.updateNavInfo(navInfo)
            } else {
                super.handleMessage(msg)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        turnByTurnManager = TurnByTurnManager.createInstance()
        handlerThread = HandlerThread("RadarNavInfoThread", Process.THREAD_PRIORITY_DEFAULT).apply {
            start()
            incomingMessenger = Messenger(IncomingNavHandler(looper))
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        return incomingMessenger.binder
    }

    override fun onDestroy() {
        handlerThread?.quitSafely()
        handlerThread = null
        super.onDestroy()
    }
}
