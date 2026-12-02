package com.avalon.helper;

import android.app.Application;

/** 进程一启动就装上崩溃上报（比 Activity 更早，任何早期崩溃都能报回来） */
public class HelperApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(Thread.getDefaultUncaughtExceptionHandler()));
    }
}
