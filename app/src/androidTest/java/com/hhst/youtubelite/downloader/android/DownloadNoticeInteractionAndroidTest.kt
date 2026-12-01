package com.hhst.youtubelite.downloader.android

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityServiceInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.*
import com.hhst.youtubelite.App
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.AppLocale
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.data.media.*
import com.hhst.youtubelite.downloader.core.*
import com.hhst.youtubelite.downloader.resolve.DownloadCatalogSource
import com.hhst.youtubelite.downloader.ui.*
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.music.MusicActivity
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.components.MainTabs
import java.io.File
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.koin.core.context.GlobalContext
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.lifecycle.Lifecycle

/** Real windows and real input while feedback is still visible, not after its timeout. */
class DownloadNoticeInteractionAndroidTest {
    @get:Rule val animations=SystemAnimationsRule()
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val app get()=instrumentation.targetContext
    private val activities=mutableListOf<Activity>()
    private val lifecycle=ActivityLifecycleMonitorRegistry.getInstance()
    private val callback=ActivityLifecycleCallback { activity,stage -> if(stage==Stage.CREATED) activities.add(activity) }
    private lateinit var oldCoordinator:DownloadCoordinator
    private lateinit var oldCatalogs:DownloadCatalogSource
    private var oldLanguage:String?=null
    private var oldAccessibilityFlags=0

    @Before fun setup() {
        (app.applicationContext as App).startMediaRuntime()
        val koin=GlobalContext.get()
        oldCoordinator=koin.get();oldCatalogs=koin.get()
        val harness=DownloadAndroidHarness()
        koin.declare<DownloadCoordinator>(harness.coordinator,allowOverride=true)
        koin.declare<DownloadCatalogSource>(FakeCatalogs(),allowOverride=true)
        oldLanguage=AppLocale.tag(app)
        instrumentation.runOnMainSync {
            lifecycle.addLifecycleCallback(callback)
            AppLocale.apply(app,"en")
        }
        MediaSession.initialize(MemoryAuthStore())
        val serviceInfo=instrumentation.uiAutomation.serviceInfo
        oldAccessibilityFlags=serviceInfo.flags
        serviceInfo.flags=serviceInfo.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        instrumentation.uiAutomation.serviceInfo=serviceInfo
    }

    @After fun restore() {
        instrumentation.runOnMainSync {
            activities.asReversed().filterNot { it.isDestroyed }.forEach { it.finish() }
            lifecycle.removeLifecycleCallback(callback)
            oldLanguage?.let { AppLocale.apply(app,it) }
        }
        instrumentation.waitForIdleSync()
        val koin=GlobalContext.get()
        if(::oldCoordinator.isInitialized) koin.declare<DownloadCoordinator>(oldCoordinator,allowOverride=true)
        if(::oldCatalogs.isInitialized) koin.declare<DownloadCatalogSource>(oldCatalogs,allowOverride=true)
        val preferences=koin.get<ExtensionManager>()
        MediaSession.initialize(PreferencesAuthStore(app)) { preferences.isEnabled(PreferenceKeys.PRIVATE_BROWSING) }
        val serviceInfo=instrumentation.uiAutomation.serviceInfo;serviceInfo.flags=oldAccessibilityFlags
        instrumentation.uiAutomation.serviceInfo=serviceInfo
    }

    @Test fun singleNoticeAllowsBottomNavigationBeforeTimeout()=exercise("single-navigation")
    @Test fun playlistNoticeAllowsBottomNavigationBeforeTimeout()=exercise("playlist-navigation",batch=true)
    @Test fun legacyShareNoticeAllowsBottomNavigationBeforeTimeout()=exercise("legacy-navigation",legacy=true)
    @Test fun viewActionStillOpensTheEnqueuedBatch()=exercise("view",action="view")
    @Test fun backWhileNoticeIsVisibleReachesTheUnderlyingPage()=exercise("back",action="back")
    @Test fun noticeStillDismissesAutomatically()=exercise("timeout",action="timeout")

    private fun exercise(case:String,batch:Boolean=false,legacy:Boolean=false,action:String="navigation") {
        val report=JSONObject().put("case",case)
        val run=InstrumentationRegistry.getArguments().getString("evidenceRun") ?: "unlabelled"
        val prefix="download-notice-$run-$case"
        val intent=Intent(app,HomeActivity::class.java).putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true)
            .putExtra(HomeActivity.EXTRA_SIGNED_IN,false)
        try {
            ActivityScenario.launch<HomeActivity>(intent).use { scenario ->
                lateinit var home:HomeActivity;scenario.onActivity { home=it }
                var source:Activity=home
                await("Home is ready") { home.hasWindowFocus() }
                if(action=="back") {
                    instrumentation.runOnMainSync {
                        home.startActivity(requireNotNull(MainTabs.intent(home,MainTab.Music,false))
                            .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE,true))
                    }
                    await("Music root is focused") { activities.filterIsInstance<MusicActivity>().any { it.hasWindowFocus() } }
                    instrumentation.runOnMainSync { source=activities.filterIsInstance<MusicActivity>().last() }
                }
                instrumentation.runOnMainSync {
                    if(batch) DownloadUi.showBatchConfirm(source,BatchSnapshot(BatchSource.PLAYLIST,"Notice playlist",
                        listOf(DownloadRequest("noticeTes01","One"),DownloadRequest("noticeTes02","Two"))))
                    else if(legacy) source.startActivity(DownloadSheetActivity.singleIntent(source,"noticeTes01","Notice clip",null,null)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    else DownloadUi.showSingleConfirm(source,"noticeTes01","Notice clip")
                }
                // Confirmation is a Compose Dialog with its own focused window; the Activity decor correctly does not own focus while that dialog is open.
                await("Confirmation activity is resumed") {
                    activities.filterIsInstance<DownloadSheetActivity>().any {
                        it.lifecycle.currentState == Lifecycle.State.RESUMED && !it.isFinishing
                    }
                }
                val download=app.getString(R.string.download)
                click(download)
                val added=app.getString(R.string.download_added)
                awaitNode("Feedback becomes visible") { it.text?.toString()==added }
                val shownAt=SystemClock.uptimeMillis()
                lateinit var sheet:DownloadSheetActivity
                instrumentation.runOnMainSync {
                    sheet=activities.filterIsInstance<DownloadSheetActivity>().last()
                    report.put("sourceFocusedDuringNotice",source.hasWindowFocus()).put("sourceLifecycle",(source as ComponentActivity).lifecycle.currentState.name)
                        .put("noticeHeightPx",sheet.window.decorView.height).put("screenHeightPx",source.window.decorView.height)
                        .put("noticeFlags",sheet.window.attributes.flags).put("noticeY",sheet.window.attributes.y)
                }
                instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                    try { File(app.filesDir,"$prefix-before.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) } }
                    finally { bitmap.recycle() }
                }
                when(action) {
                    "view" -> {
                        click(app.getString(R.string.download_view))
                        await("View opens download manager",1_500) { activities.filterIsInstance<DownloadActivity>().any { it.hasWindowFocus() } }
                        instrumentation.runOnMainSync {
                            val manager=activities.filterIsInstance<DownloadActivity>().last()
                            assertFalse("The enqueued batch must be retained",manager.intent.getStringExtra(DownloadUi.EXTRA_BATCH_ID).isNullOrBlank())
                        }
                    }
                    "back" -> {
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                        await("Back must reach Home while feedback is visible",1_500) { home.hasWindowFocus() }
                    }
                    "timeout" -> {
                        val deadline=SystemClock.uptimeMillis()+8_000
                        while (findNode { it.text?.toString()==added } != null && SystemClock.uptimeMillis()<deadline) SystemClock.sleep(20)
                        assertNull("The notice itself must auto-dismiss",findNode { it.text?.toString()==added })
                        await("Focus returns to the source") { source.hasWindowFocus() }
                    }
                    else -> {
                        lateinit var bounds:Rect
                        instrumentation.runOnMainSync { bounds=requireNotNull(tagBounds(source.window.decorView,"nav-Music")) }
                        tap(bounds.center.x,bounds.center.y)
                        await("Bottom navigation must respond while feedback is visible",1_500) {
                            activities.filterIsInstance<MusicActivity>().any { it.hasWindowFocus() }
                        }
                    }
                }
                report.put("interactionMs",SystemClock.uptimeMillis()-shownAt).put("passed",true)
                if(action!="timeout") assertTrue("The interaction must finish before the old four-second lock expires",SystemClock.uptimeMillis()-shownAt<2_000)
            }
        } finally { File(app.filesDir,"$prefix.json").writeText(report.toString()) }
    }

    private fun click(label:String) {
        var node=awaitNode("Clickable $label") { it.text?.toString()==label||it.contentDescription?.toString()==label }
        while(!node.isClickable) node=requireNotNull(node.parent)
        assertTrue("Accessibility click must be handled",node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun awaitNode(message:String,predicate:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo {
        val deadline=SystemClock.uptimeMillis()+10_000
        while(SystemClock.uptimeMillis()<deadline) {
            findNode(predicate)?.let { return it }
            SystemClock.sleep(20)
        }
        throw AssertionError(message)
    }

    private fun findNode(predicate:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo? {
        fun find(node:AccessibilityNodeInfo?):AccessibilityNodeInfo? {
            if(node==null)return null
            if(predicate(node))return node
            for(i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
            return null
        }
        for(window in instrumentation.uiAutomation.windows.sortedByDescending { it.layer }) {
            find(window.root)?.let { return it }
        }
        return null
    }

    private fun await(message:String,timeout:Long=10_000,condition:()->Boolean) {
        val deadline=SystemClock.uptimeMillis()+timeout;var ready=false
        while(!ready&&SystemClock.uptimeMillis()<deadline) {
            instrumentation.runOnMainSync { ready=condition() }
            if(!ready)SystemClock.sleep(20)
        }
        assertTrue(message,ready)
    }

    private fun tap(x:Float,y:Float) {
        val down=SystemClock.uptimeMillis()
        for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0);event.source=InputDevice.SOURCE_TOUCHSCREEN
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            SystemClock.sleep(20)
        }
    }

    private fun tagBounds(view:View,tag:String):Rect? {
        fun node(root:SemanticsNode):SemanticsNode?=if(root.config.getOrNull(SemanticsProperties.TestTag)==tag)root
            else root.children.firstNotNullOfOrNull(::node)
        val owner=runCatching { view.javaClass.getMethod("getSemanticsOwner").invoke(view) as SemanticsOwner }.getOrNull()
        owner?.let { node(it.rootSemanticsNode) }?.let { return it.boundsInWindow }
        if(view is ViewGroup)for(i in 0 until view.childCount)tagBounds(view.getChildAt(i),tag)?.let { return it }
        return null
    }
}
