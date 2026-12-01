@file:OptIn(UnstableApi::class)
package com.hhst.youtubelite.player.engine

import androidx.annotation.OptIn
import androidx.media3.datasource.DataSource
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import androidx.media3.datasource.cache.CacheDataSource
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.extractor.MediaRequestPlan
import com.hhst.youtubelite.player.datasource.MediaSourceResolver
import com.hhst.youtubelite.player.datasource.PlayerDataSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/** Test-only observation of actual Media3 transfers, including partial/in-flight reads. */
internal class PlaybackTraffic(engine:PlaybackEngine) : AutoCloseable {
    data class Snapshot(val network:Long,val local:Long,val requests:Long)
    private class Transfer(val path:String?,val network:Boolean,val position:Long,val length:Long) {
        val startedNs=System.nanoTime()
        val bytes=AtomicLong()
        @Volatile var endedNs=0L
    }
    private val network=AtomicLong()
    private val local=AtomicLong()
    private val requests=AtomicLong()
    private val active=ConcurrentHashMap<DataSource,Transfer>()
    private val transfers=ConcurrentLinkedQueue<Transfer>()
    private val resolver=PlaybackEngine::class.java.getDeclaredField("resolver").apply { isAccessible=true }.get(engine) as MediaSourceResolver
    private val field=MediaSourceResolver::class.java.getDeclaredField("dataSources").apply { isAccessible=true }
    private val original=field.get(resolver) as PlayerDataSource
    private var installed=false
    private val listener=object:TransferListener {
        override fun onTransferInitializing(source:DataSource,spec:DataSpec,isNetwork:Boolean)=Unit
        override fun onTransferStart(source:DataSource,spec:DataSpec,isNetwork:Boolean) {
            val transfer=Transfer(spec.uri.path,isNetwork,spec.position,spec.length)
            active[source]=transfer;transfers.add(transfer)
            if(isNetwork) requests.incrementAndGet()
        }
        override fun onBytesTransferred(source:DataSource,spec:DataSpec,isNetwork:Boolean,count:Int) {
            (if(isNetwork)network else local).addAndGet(count.toLong())
            active[source]?.bytes?.addAndGet(count.toLong())
        }
        override fun onTransferEnd(source:DataSource,spec:DataSpec,isNetwork:Boolean) {
            active.remove(source)?.endedNs=System.nanoTime()
        }
    }
    private fun observe(source:DataSource)=source.also { it.addTransferListener(listener) }
    private fun observe(factory:DataSource.Factory)=DataSource.Factory { observe(factory.createDataSource()) }

    fun install() {
        check(!installed)
        val manifest:(MediaRequestPlan?)->DataSource.Factory={ observe(original.manifest(it)) }
        val formats:(List<Format>,Boolean,Boolean,(() -> Unit)?)->DataSource.Factory={ values,dash,cached,slow ->
            observe(original.formats(values,dash,cached,slow))
        }
        val hls:(MediaRequestPlan)->HlsDataSourceFactory={ plan ->
            val factory=original.vodHls(plan)
            HlsDataSourceFactory { type -> observe(factory.createDataSource(type)) }
        }
        val hlsMedia:(MediaRequestPlan)->CacheDataSource={ plan ->
            requireNotNull(original.vodHlsMedia(plan)).also { it.addTransferListener(listener) }
        }
        // No product hook or alternate transport: decorate the exact original factories.
        val constructor=PlayerDataSource::class.java.declaredConstructors.single { it.parameterCount==8 && !it.isSynthetic }
            .apply { isAccessible=true }
        val observed=constructor.newInstance(observe(original.ytDash),observe(original.ytProgressive),
            observe(original.ytLiveProgressive),observe(original.live),manifest,formats,hls,hlsMedia)
        field.set(resolver,observed);installed=true
    }
    fun snapshot()=Snapshot(network.get(),local.get(),requests.get())
    fun delta(start:Snapshot):JSONObject {
        val end=snapshot()
        return JSONObject().put("networkBodyBytes",end.network-start.network).put("localReadBytes",end.local-start.local)
            .put("networkRequestsStarted",end.requests-start.requests)
            .put("boundary","Bytes delivered during the action-to-ready interval, including reads already in flight. Full-session timeline records tail preloading separately.")
    }
    fun report()=JSONObject().put("networkBodyBytes",network.get()).put("localReadBytes",local.get())
        .put("networkRequestsStarted",requests.get()).put("activeTransfers",active.size)
        .put("scope","Actual Media3 upstream response-body bytes versus local reads; excludes fixture metadata stubs and HTTP headers/TCP overhead. No estimated bitrate multiplication.")
        .put("transfers",JSONArray(transfers.map { transfer -> JSONObject().put("path",transfer.path)
            .put("network",transfer.network).put("position",transfer.position).put("requestedLength",transfer.length)
            .put("startedNs",transfer.startedNs).put("endedNs",transfer.endedNs).put("bytes",transfer.bytes.get()) }))
    fun awaitStopped():Boolean {
        val deadline=System.nanoTime()+2_000_000_000L
        while(active.isNotEmpty() && System.nanoTime()<deadline) Thread.sleep(10)
        return active.isEmpty()
    }
    override fun close() { if(installed) { field.set(resolver,original);installed=false } }
}
