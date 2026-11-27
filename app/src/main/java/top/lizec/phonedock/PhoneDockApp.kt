package top.lizec.phonedock

import android.app.Application
import top.lizec.phonedock.runtime.DockRuntime

class PhoneDockApp : Application() {
    val runtime: DockRuntime by lazy { DockRuntime(this) }
}
