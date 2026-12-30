package com.velox.ai

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * Application entry point. Hilt builds the dependency graph here.
 * All heavy singletons (Room, Gemini client, agent orchestrator…) are created lazily on first use.
 */
@HiltAndroidApp
class VeloxApp : Application()
