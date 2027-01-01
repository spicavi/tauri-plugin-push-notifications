package app.tauri.pushnotifications

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import app.tauri.plugin.Invoke
import app.tauri.plugin.JSObject
import app.tauri.plugin.PluginManager
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNotificationManager
import org.robolectric.util.ReflectionHelpers

/** Android's limit of alarms per app, checked before replacing one. */
@Implements(AlarmManager::class)
class LimitedAlarms : ShadowAlarmManager() {
    @Implementation
    override fun setAndAllowWhileIdle(type: Int, at: Long, operation: PendingIntent) {
        check(scheduledAlarms.size < limit) { "Maximum limit of concurrent alarms" }
        super.setAndAllowWhileIdle(type, at, operation)
    }

    companion object {
        var limit = 500
    }
}

/** Android drops updates over its rate limit, and everything while [off]. */
@Implements(NotificationManager::class)
class LossyNotifications : ShadowNotificationManager() {
    @Implementation
    override fun notify(tag: String?, id: Int, notification: Notification) {
        if (off) return
        if (drop > 0 && activeNotifications.any { it.tag == tag && it.id == id }) drop--
        else super.notify(tag, id, notification)
    }

    companion object {
        var drop = 0
        var off = false
    }
}

/** Drives the plugin the way Tauri does: commands in, events out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PushNotificationsPluginTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val events = mutableListOf<Pair<String, JSObject>>()
    private lateinit var plugin: PushNotificationsPlugin

    @Before
    fun setUp() {
        val launcher = ComponentName(app, ComponentActivity::class.java)
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(launcher)
            addIntentFilterForActivity(
                launcher,
                IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
            )
        }
        shadowOf(manager).setNotificationsEnabled(true)
        // Android creates manifest providers at process start, Robolectric on
        // first use.
        app.contentResolver
            .acquireContentProviderClient("${app.packageName}.tauri-push-notifications")!!
    }

    /** Statics outlive a test. */
    @After
    fun resetStatics() {
        ReflectionHelpers.getField<MutableSet<String>>(Events, "armed").clear()
        ReflectionHelpers.getField<MutableMap<String, Any>>(Events, "queued").clear()
        Events.trigger = null
        Events.host = null
        LimitedAlarms.limit = 500
        LossyNotifications.drop = 0
        LossyNotifications.off = false
        ReflectionHelpers.setField(PushToken, "registration", null)
        ReflectionHelpers.setField(PushToken, "returned", null)
    }

    private fun launch(intent: Intent = Intent(), saved: Bundle? = null) =
        Robolectric.buildActivity(ComponentActivity::class.java, intent).also {
            it.create(saved)
            loadPlugin(it)
        }

    private fun loadPlugin(activity: ActivityController<ComponentActivity>) {
        plugin = PushNotificationsPlugin(activity.get())
        PluginManager.load(WebView(activity.get()), "push-notifications", plugin, "{}")
        Events.trigger = { event, payload -> events.add(event to payload) }
    }

    /** The resolved payload; throws the message of a rejection. */
    private fun call(command: String, args: String = "{}"): JSONObject? {
        val result = send(command, args)
        ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS)
        return result()!!.getOrThrow()
    }

    /** Like [call] without awaiting; null while there is no answer. */
    private fun send(command: String, args: String): () -> Result<JSONObject?>? {
        var result: Result<JSONObject?>? = null
        val respond = { fn: Long, data: String ->
            result =
                if (fn == 1L) Result.failure(Exception(JSONObject(data).getString("message")))
                else Result.success(if (data == "null") null else JSONObject(data))
        }
        plugin.handle!!.invoke(Invoke(0, command, 0, 1, respond, args, plugin.jsonMapper()))
        return { result }
    }

    private fun rejects(command: String, args: String) =
        assertTrue(runCatching { call(command, args) }.isFailure)

    private fun arm(event: String) = call("startNotificationEvents", """{"event":"$event"}""")

    private fun ids(command: String) =
        call(command)!!.getJSONArray("ids").let { ids -> (0 until ids.length()).map { ids.get(it) } }

    private fun tapOf(notification: Notification): Intent =
        shadowOf(notification.contentIntent).savedIntent

    private fun fireAlarm() {
        shadowOf(shadowOf(alarms).nextScheduledAlarm!!.operation).savedIntent.let {
            LocalNotificationPublisher().onReceive(app, it)
        }
    }

    private fun scheduleAndFire(id: Int, data: String = """{"route":"/a","from":"me"}"""): Intent {
        call("scheduleLocal", """{"id":$id,"title":"T","body":"B","atMs":1.0,"data":$data}""")
        fireAlarm()
        return tapOf(shadowOf(manager).getNotification(id))
    }

    // MARK: Events and taps

    @Test
    fun coldStartTapWaitsForItsOwnListener() {
        launch()
        val activity = launch(scheduleAndFire(1))
        arm("notificationReceived")
        assertEquals(emptyList<Any>(), events)
        arm("notificationTapped")

        val (event, tap) = events.single()
        assertEquals("notificationTapped", event)
        assertEquals("T", tap.getString("title"))
        assertEquals("B", tap.getString("body"))
        assertEquals("""{"route":"\/a","from":"me"}""", tap.getJSONObject("data").toString())

        activity.recreate()
        ShadowLooper.idleMainLooper()
        assertEquals(1, events.size)
    }

    @Test
    fun nullArmsEveryEvent() {
        launch()
        launch(scheduleAndFire(1))
        call("startNotificationEvents")
        assertEquals("notificationTapped", events.single().first)
    }

    @Test
    fun launchReplayedFromRecentsIsNotATap() {
        launch()
        launch(scheduleAndFire(1).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        arm("notificationTapped")
        assertEquals(emptyList<Any>(), events)
    }

    @Test
    fun splashForwardingItsExtrasIsOneTap() {
        val tap = Intent().putExtra("google.message_id", "m").putExtra("route", "/x")
        val splash = Robolectric.buildActivity(ComponentActivity::class.java, tap).create()
        launch(Intent().putExtras(splash.get().intent))
        arm("notificationTapped")
        assertEquals(1, events.size)
    }

    @Test
    fun reloadedPageGetsWhatArrivedWhileItLoaded() {
        val activity = launch()
        arm("notificationTapped")
        call("stopNotificationEvents", """{"event":"notificationTapped"}""")
        activity.newIntent(Intent().putExtra("google.message_id", "m").putExtra("route", "/x"))
        ShadowLooper.idleMainLooper()
        assertEquals(0, events.size)
        arm("notificationTapped")
        assertEquals(1, events.size)
    }

    @Test
    fun recreatedPageGetsEventsOnceItListensAgain() {
        launch()
        val tap = scheduleAndFire(1)
        val activity = launch()
        repeat(2) {
            arm("notificationTapped")
            events.clear()
            activity.recreate().newIntent(Intent(tap))
            ShadowLooper.idleMainLooper()
            assertEquals("the new page is not listening yet", 0, events.size)
            arm("notificationTapped")
            assertEquals(1, events.size)
        }
        // Another window's page does not affect this one's listeners.
        Robolectric.buildActivity(ComponentActivity::class.java).create().recreate()
        activity.newIntent(Intent(tap))
        ShadowLooper.idleMainLooper()
        assertEquals(2, events.size)
    }

    /** The system killed the app and a new notification brings it back. */
    @Test
    fun tapOnRestoredActivityArrivesBeforeThePluginLoads() {
        launch()
        val old = scheduleAndFire(1)
        val new = scheduleAndFire(2, """{"route":"/new"}""")
        val activity = Robolectric.buildActivity(ComponentActivity::class.java, old)
        activity.create(Bundle()).newIntent(new)
        loadPlugin(activity)
        arm("notificationTapped")
        assertEquals("/new", events.single().second.getJSONObject("data").getString("route"))
    }

    @Test
    fun fcmTapKeepsOnlyTheSendersData() {
        launch(
            Intent()
                .putExtra("google.message_id", "m")
                .putExtra("google.sent_time", 1L)
                .putExtra("gcm.n.analytics_data", Bundle())
                .putExtra("from", "123")
                .putExtra("collapse_key", "c")
                .putExtra("message_type", "gcm")
                .putExtra("route", "/b")
        )
        arm("notificationTapped")
        assertEquals("""{"data":{"route":"\/b"}}""", events.single().second.toString())
    }

    @Test
    fun dataOnlyMessageIsReportedOnlyInForeground() {
        launch()
        arm("notificationReceived")
        val service = Robolectric.setupService(PushNotificationsService::class.java)
        val message = RemoteMessage.Builder("to").addData("k", "v").build()
        setImportance(android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE)
        service.onMessageReceived(message)
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<Any>(), events)

        setImportance(android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
        service.onMessageReceived(message)
        ShadowLooper.idleMainLooper()
        assertEquals("v", events.single().second.getJSONObject("data").getString("k"))
    }

    private fun setImportance(value: Int) {
        val process = android.app.ActivityManager.RunningAppProcessInfo()
        process.pid = android.os.Process.myPid()
        process.importance = value
        shadowOf(app.getSystemService(android.app.ActivityManager::class.java))
            .setProcesses(listOf(process))
    }

    @Test
    fun onlyTokensRegistrationDidNotReturnAreEvents() {
        launch()
        arm("pushTokenRefreshed")
        val registration = TaskCompletionSource<String>()
        PushToken.registering(registration.task)
        PushToken.refreshed("first")
        registration.setResult("first")
        ShadowLooper.idleMainLooper()
        PushToken.refreshed("first")
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<Any>(), events)

        PushToken.refreshed("second")
        ShadowLooper.idleMainLooper()
        assertEquals("second", events.single().second.getString("token"))
    }

    // MARK: Reminders

    @Test
    fun reminderIsPendingUntilItFiresOrIsCancelled() {
        launch()
        call("scheduleLocal", """{"id":1,"title":"a","atMs":5000}""")
        call("scheduleLocal", """{"id":-2,"title":"b","atMs":9000}""")
        call("scheduleLocal", """{"id":3,"title":"c","atMs":9500}""")
        assertEquals(setOf(1, -2, 3), ids("getPendingLocal").toSet())
        call("cancelLocal", """{"ids":[-2]}""")
        fireAlarm()
        assertEquals(listOf(3), ids("getPendingLocal"))
        assertEquals(1, manager.activeNotifications.size)
    }

    @Test
    @Config(shadows = [LimitedAlarms::class])
    fun alarmLimitRejectsWithoutSideEffects() {
        launch()
        call("scheduleLocal", """{"id":1,"title":"a","atMs":5000}""")
        LimitedAlarms.limit = 1
        rejects("scheduleLocal", """{"id":2,"title":"b","atMs":5000}""")
        rejects("scheduleLocal", """{"id":1,"title":"new","atMs":9000}""")
        launch() // sets the alarms again
        assertEquals(listOf(1), ids("getPendingLocal"))
        fireAlarm()
        assertEquals(
            "a",
            shadowOf(manager).getNotification(1).extras.getString(Notification.EXTRA_TITLE),
        )
    }

    @Test
    fun corruptReminderIsDropped() {
        app.getSharedPreferences(LEDGER_PREFS, Context.MODE_PRIVATE).edit()
            .putString("1", "{").putString("2", """{"title":"T","atMs":5000}""").commit()
        launch()
        assertEquals(listOf(2), ids("getPendingLocal"))
    }

    @Test
    fun alarmOnItsWayDoesNotConsumeTheReplacement() {
        launch()
        call("scheduleLocal", """{"id":1,"title":"today","atMs":5000}""")
        val alarm = shadowOf(alarms).nextScheduledAlarm!!.operation
        val onItsWay = Intent(shadowOf(alarm).savedIntent)
        call("scheduleLocal", """{"id":1,"title":"tomorrow","atMs":9000}""")
        LocalNotificationPublisher().onReceive(app, onItsWay)
        assertEquals(0, manager.activeNotifications.size)
        assertEquals(listOf(1), ids("getPendingLocal"))
    }

    @Test
    fun rebootRestoresReminders() {
        launch()
        call("scheduleLocal", """{"id":7,"title":"T","atMs":5000,"data":{"k":"v"}}""")
        val alarm = shadowOf(alarms).nextScheduledAlarm!!
        alarms.cancel(alarm.operation!!)
        alarm.operation!!.cancel()
        assertNull(shadowOf(alarms).peekNextScheduledAlarm())

        app.sendBroadcast(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(app.packageName))
        ShadowLooper.idleMainLooper()
        assertEquals(5000, shadowOf(alarms).peekNextScheduledAlarm()!!.triggerAtMs)
        fireAlarm()
        assertEquals(
            "T",
            shadowOf(manager).getNotification(7).extras.getString(Notification.EXTRA_TITLE),
        )
    }

    @Test
    fun restoredBackupDoesNotBringRemindersBack() {
        launch()
        call("scheduleLocal", """{"id":7,"title":"T","atMs":5000}""")
        app.getSharedPreferences(LEDGER_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(INSTALL_KEY, -1).commit()
        launch()
        assertEquals(emptyList<Any>(), ids("getPendingLocal"))
    }

    /** 0.2 stored ids only and kept the content in the alarm. */
    @Test
    fun upgradeFromIdOnlyStore() {
        app.getSharedPreferences(LEDGER_PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(LEDGER_KEY, setOf("1", "2")).commit()
        val old =
            Intent(app, LocalNotificationPublisher::class.java)
                .putExtra(EXTRA_ID, 1)
                .putExtra(EXTRA_TITLE, "old")
                .putExtra(EXTRA_DATA, hashMapOf("k" to "v"))
        alarms.set(
            AlarmManager.RTC_WAKEUP,
            5000,
            PendingIntent.getBroadcast(app, 1, old, PendingIntent.FLAG_IMMUTABLE),
        )
        launch()
        assertEquals("2 lost its alarm to a reboot", listOf(1), ids("getPendingLocal"))
        fireAlarm()
        assertEquals(emptyList<Any>(), ids("getPendingLocal"))
        launch(tapOf(shadowOf(manager).getNotification(1)))
        arm("notificationTapped")
        assertEquals("""{"k":"v"}""", events.single().second.getJSONObject("data").toString())
    }

    // MARK: Permission

    private fun status() = call("permissionStatus")!!.getString("status")

    @Test
    @Config(sdk = [26, 32])
    fun beforeAndroid13OffMeansDenied() {
        launch()
        assertEquals("granted", status())
        shadowOf(manager).setNotificationsEnabled(false)
        assertEquals("denied", status())
        assertFalse(call("requestPermission")!!.getBoolean("granted"))
    }

    @Test
    fun promptIsToldApartFromDenied() {
        shadowOf(manager).setNotificationsEnabled(false)
        launch()
        assertEquals("prompt", status())
        // What the OS reports once the user has refused or switched it off.
        shadowOf(app.packageManager)
            .setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, true)
        assertEquals("denied", status())
    }

    // MARK: Live activities

    private fun live(id: String) =
        manager.activeNotifications.single { it.tag?.endsWith(":$id") == true }

    @Test
    fun liveActivityLifecycle() {
        launch()
        rejects("updateLiveActivity", """{"id":"1","state":{}}""")
        call("endLiveActivity", """{"id":"1"}""")
        val start =
            """{"id":"1","title":"Ride","enablePush":false,
               "state":{"status":"Soon","progress":0.254,"endsAtMs":9e15,"data":{"k":"v"}}}"""
        call("startLiveActivity", start)
        rejects("startLiveActivity", start)
        scheduleAndFire(1)
        assertEquals("a reminder with the same id", 2, manager.activeNotifications.size)

        val shown = live("1").notification
        assertEquals(25, shown.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(9_000_000_000_000_000, shown.`when`)
        assertTrue(shown.flags and Notification.FLAG_ONGOING_EVENT != 0)

        call("updateLiveActivity", """{"id":"1","state":{"data":{"k":"v2"}}}""")
        val updated = live("1").notification
        assertEquals("Ride", updated.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(0, updated.extras.getInt(Notification.EXTRA_PROGRESS_MAX))

        // A new process knows it only from the OS.
        launch(tapOf(updated))
        assertEquals(listOf("1"), ids("getLiveActivities"))
        arm("notificationTapped")
        assertEquals("""{"title":"Ride","data":{"k":"v2"}}""", events.single().second.toString())

        manager.cancel(live("1").tag, 0) // dismissed by the user
        assertEquals(emptyList<Any>(), ids("getLiveActivities"))
        rejects("updateLiveActivity", """{"id":"1","state":{}}""")
    }

    @Test
    fun iconIsTheOneFirebaseUsesOrAPlainBell() {
        fun icons(id: Int): List<Int> {
            launch()
            scheduleAndFire(id)
            call("startLiveActivity", """{"id":"$id","title":"t","state":{}}""")
            return listOf(shadowOf(manager).getNotification(id), live("$id").notification)
                .map { it.smallIcon.resId }
        }
        assertEquals(List(2) { R.drawable.push_notifications_bell }, icons(1))

        val info = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
        info.applicationInfo!!.metaData =
            Bundle().apply {
                putInt(
                    "com.google.firebase.messaging.default_notification_icon",
                    android.R.drawable.ic_dialog_email,
                )
            }
        assertEquals(List(2) { android.R.drawable.ic_dialog_email }, icons(2))
    }

    @Test
    fun endedActivityStaysUntilDismissalButIsNotLive() {
        launch()
        call("startLiveActivity", """{"id":"x","title":"t","state":{"status":"first"}}""")
        call("updateLiveActivity", """{"id":"x","state":{"status":"last"}}""")
        launch() // so the last state has to come from the OS
        val dismissAt = System.currentTimeMillis() + 60_000
        call("endLiveActivity", """{"id":"x","dismissAtMs":$dismissAt}""")
        assertEquals(emptyList<Any>(), ids("getLiveActivities"))
        val left = live("x").notification
        assertEquals("last", left.extras.getString(Notification.EXTRA_TEXT))
        assertTrue(left.timeoutAfter in 1..60_000)
        assertEquals(0, left.flags and Notification.FLAG_ONGOING_EVENT)
        val ended = live("x").key

        call("endLiveActivity", """{"id":"x"}""")
        assertEquals("already ended", ended, live("x").key)

        // The system's timer for the ended one may still run for its key.
        call("startLiveActivity", """{"id":"x","title":"again","state":{}}""")
        assertNotEquals(ended, live("x").key)
        assertEquals(0, live("x").notification.timeoutAfter)
        assertEquals(listOf("x"), ids("getLiveActivities"))
        call("endLiveActivity", """{"id":"x"}""")
        assertEquals(0, manager.activeNotifications.size)
    }

    private fun statusOf(id: String) =
        live(id).notification.extras.getString(Notification.EXTRA_TEXT)

    @Test
    @Config(shadows = [LossyNotifications::class])
    fun droppedChangesArePostedAgain() {
        launch()
        call("startLiveActivity", """{"id":"x","title":"t","state":{"status":"0"}}""")
        LossyNotifications.drop = 1
        call("updateLiveActivity", """{"id":"x","state":{"status":"1"}}""")
        assertEquals("1", statusOf("x"))

        LossyNotifications.drop = 100
        rejects("updateLiveActivity", """{"id":"x","state":{"status":"2"}}""")
        assertTrue("posts in 4 s: ${100 - LossyNotifications.drop}", LossyNotifications.drop > 94)

    }

    @Test
    @Config(shadows = [LossyNotifications::class])
    fun liveNotificationStaysUntilTheEndedOneIsShown() {
        launch()
        call("startLiveActivity", """{"id":"x","title":"t","state":{"status":"live"}}""")
        LossyNotifications.off = true
        val end = send("endLiveActivity", """{"id":"x","state":{"status":"end"},"dismissAtMs":9e15}""")
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("live", statusOf("x"))
        LossyNotifications.off = false
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(end()!!.isSuccess)
        assertEquals("end", statusOf("x"))
        assertEquals("capped", 4 * 3600 * 1000L, live("x").notification.timeoutAfter)
    }

    @Test
    @Config(shadows = [LossyNotifications::class])
    fun waitingEndDoesNotUndoADismissal() {
        launch()
        call("startLiveActivity", """{"id":"x","title":"t","state":{}}""")
        LossyNotifications.off = true
        val end = send("endLiveActivity", """{"id":"x","dismissAtMs":9e15}""")
        manager.cancel(live("x").tag, live("x").id)
        LossyNotifications.off = false
        ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(end()!!.isSuccess)
        assertEquals(0, manager.activeNotifications.size)
    }

    /** The process died after posting the ended one, before removing the other. */
    @Test
    fun interruptedEndCanBeRepeated() {
        launch()
        call("startLiveActivity", """{"id":"x","title":"t","state":{}}""")
        val before = live("x")
        call("endLiveActivity", """{"id":"x","dismissAtMs":9e15}""")
        manager.notify(before.tag, before.id, before.notification)
        launch()
        assertEquals(listOf("x"), ids("getLiveActivities"))
        call("endLiveActivity", """{"id":"x","dismissAtMs":9e15}""")
        assertNotEquals(before.key, live("x").key)
        assertEquals(emptyList<Any>(), ids("getLiveActivities"))
    }

    @Test
    fun unawaitedCallsEndInTheLastOne() {
        launch()
        val state = """"title":"t","state":{}"""
        send("startLiveActivity", """{"id":"x",$state}""")
        send("endLiveActivity", """{"id":"x","dismissAtMs":9e15}""")
        send("startLiveActivity", """{"id":"x",$state}""")
        call("endLiveActivity", """{"id":"x","dismissAtMs":9e15}""")
        assertEquals(0, live("x").notification.flags and Notification.FLAG_ONGOING_EVENT)
        call("startLiveActivity", """{"id":"x",$state}""")
        call("endLiveActivity", """{"id":"x"}""")
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test
    @Config(shadows = [LossyNotifications::class])
    fun laterChangeReplacesAWaitingOne() {
        launch()
        call("startLiveActivity", """{"id":"x","title":"t","state":{}}""")
        LossyNotifications.drop = 1
        val older = send("updateLiveActivity", """{"id":"x","state":{"status":"1"}}""")
        assertNull(older())
        call("updateLiveActivity", """{"id":"x","state":{"status":"2"}}""")
        assertTrue(older()!!.isSuccess)
        assertEquals("2", statusOf("x"))
    }

    @Test
    @Config(shadows = [LossyNotifications::class])
    fun startWaitsUntilItIsShown() {
        launch()
        LossyNotifications.off = true
        val start = """{"id":"x","title":"t","state":{}}"""
        val first = send("startLiveActivity", start)
        assertTrue("already starting", send("startLiveActivity", start)()!!.isFailure)
        assertNull(first())
        ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(first()!!.isFailure)
        LossyNotifications.off = false
        call("startLiveActivity", start)
    }

    @Test
    @Config(shadows = [LossyNotifications::class])
    fun waitingUpdateDoesNotUndoADismissal() {
        launch()
        call("startLiveActivity", """{"id":"x","title":"t","state":{}}""")
        LossyNotifications.drop = 1
        val update = send("updateLiveActivity", """{"id":"x","state":{"status":"1"}}""")
        manager.cancel(live("x").tag, 0)
        ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(update()!!.isFailure)
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test
    @Config(sdk = [36])
    fun android16AsksForALiveUpdate() {
        launch()
        call("startLiveActivity", """{"id":"x","title":"t","state":{"progress":0.5}}""")
        val shown = live("x").notification
        assertEquals(
            Notification.ProgressStyle::class.java.name,
            shown.extras.getString(Notification.EXTRA_TEMPLATE),
        )
        assertEquals(50, shown.extras.getInt(Notification.EXTRA_PROGRESS))
        assertTrue(shown.extras.getBoolean("android.requestPromotedOngoing"))
    }
}
