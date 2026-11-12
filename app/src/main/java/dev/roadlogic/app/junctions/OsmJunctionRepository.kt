package dev.roadlogic.app.junctions

import kotlinx.coroutines.flow.asStateFlow
import android.content.Context
import com.google.gson.JsonParser
import dev.roadlogic.app.routing.RoutePlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.FormBody
import java.io.File
import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import kotlin.math.*

/** Bounded development acquisition. Full way node membership prevents proximity-only counting. */
class OsmJunctionRepository(context: Context) {
    private val mutableSignals = kotlinx.coroutines.flow.MutableStateFlow<List<dev.roadlogic.app.Coordinates>>(emptyList())
    val signals = mutableSignals.asStateFlow()
    private val mutableLoading = kotlinx.coroutines.flow.MutableStateFlow(false)
    val loading = mutableLoading.asStateFlow()
    private val mutableError = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val error = mutableError.asStateFlow()
    private val cache = File(context.filesDir, "junction-cache").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("junctions", Context.MODE_PRIVATE)

    /** Loads one bounded OSM API tile near the map center without requiring a route. */
    suspend fun loadVisibleSignals(visible: OsmMapBounds): List<dev.roadlogic.app.Coordinates> = withContext(Dispatchers.IO) {
        mutableLoading.value = true
        mutableError.value = null
        try {
        val centerLat = (visible.south + visible.north) / 2.0
        val centerLon = (visible.west + visible.east) / 2.0
        // The OSM map endpoint caps each response at 50,000 nodes. A 0.005° tile is a
        // small, predictable request; panning loads adjacent tiles at the normal rate limit.
        val south = floor(centerLat * 200.0) / 200.0
        val west = floor(centerLon * 200.0) / 200.0
        val north = south + 0.005
        val east = west + 0.005
        val bounds = "$south,$west,$north,$east"
        val file = File(cache, "signals-${bounds.hashCode()}.xml")
        if (!file.exists() || System.currentTimeMillis() - file.lastModified() > 7 * 86_400_000L) {
            if (System.currentTimeMillis() - prefs.getLong("lastQuery", 0L) >= 60_000L) {
                prefs.edit().putLong("lastQuery", System.currentTimeMillis()).apply()
                try {
                    val endpoint = prefs.getString("mapEndpoint", "https://api.openstreetmap.org/api/0.6/map")!!
                    val url = "$endpoint?bbox=$west,$south,$east,$north"
                    client.newCall(Request.Builder().url(url).header("User-Agent", "RoadLogic/0.1 (https://github.com/outward0561/roadlogic)").get().build()).execute().use {
                        if (!it.isSuccessful) error("OpenStreetMap signal service returned HTTP ${it.code}")
                        val body = it.body ?: error("OpenStreetMap returned an empty response")
                        if (body.contentLength() > 8_000_000L) error("OpenStreetMap tile exceeded the size limit")
                        val payload = body.bytes()
                        parseOsmSignalNodes(payload)
                        file.writeBytes(payload)
                    }
                } catch (failure: Exception) {
                    mutableError.value = failure.message ?: "OpenStreetMap signal data is unavailable"
                }
            } else if (!file.exists()) {
                mutableError.value = "Waiting for the OpenStreetMap query limit"
            }
        }
        if (!file.exists() || System.currentTimeMillis() - file.lastModified() > 30 * 86_400_000L) return@withContext emptyList()
        val signals = runCatching { parseOsmSignalNodes(file.readBytes()) }.getOrElse {
            mutableError.value = "Cached OSM signal data is invalid"
            emptyList()
        }
        mutableSignals.value = signals
        signals
        } finally {
            mutableLoading.value = false
        }
    }

    private fun parseOsmSignalNodes(xml: ByteArray): List<dev.roadlogic.app.Coordinates> {
        val points = mutableListOf<dev.roadlogic.app.Coordinates>()
        val factory = SAXParserFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        factory.newSAXParser().parse(ByteArrayInputStream(xml), object : DefaultHandler() {
            private var latitude: Double? = null
            private var longitude: Double? = null
            private var isNode = false
            private var isSignal = false
            override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
                when (qName) {
                    "node" -> {
                        isNode = true
                        latitude = attributes.getValue("lat")?.toDoubleOrNull()
                        longitude = attributes.getValue("lon")?.toDoubleOrNull()
                    }
                    "tag" -> if (isNode && attributes.getValue("k") == "highway" && attributes.getValue("v") == "traffic_signals") isSignal = true
                }
            }
            override fun endElement(uri: String?, localName: String?, qName: String) {
                if (qName == "node") {
                    if (isSignal) runCatching { dev.roadlogic.app.Coordinates(latitude!!, longitude!!) }.getOrNull()?.let(points::add)
                    isNode = false
                    isSignal = false
                }
            }
        })
        return points.distinct()
    }
    suspend fun analyse(routes: List<RoutePlan>): Map<String,JunctionAnalysis> = withContext(Dispatchers.IO) {
        val points = routes.flatMap { it.points }
        val south = floor(points.minOf { it.latitude }*100)/100-0.01
        val west = floor(points.minOf { it.longitude }*100)/100-0.01
        val north = ceil(points.maxOf { it.latitude }*100)/100+0.01
        val east = ceil(points.maxOf { it.longitude }*100)/100+0.01
        require((north-south)*(east-west) <= 0.03) { "Junction coverage unavailable for this long route" }
        val bounds = "$south,$west,$north,$east"
        val file = File(cache, bounds.hashCode().toString()+".json")
        val fresh = file.exists() && System.currentTimeMillis()-file.lastModified()<7*86400000L
        if (!fresh && System.currentTimeMillis()-prefs.getLong("lastQuery",0)>60000) {
            prefs.edit().putLong("lastQuery",System.currentTimeMillis()).apply()
            val query = "[out:json][timeout:20];way[highway]($bounds);(._;>;);out body;"
            runCatching {
                val endpoint = prefs.getString("endpoint", "https://overpass-api.de/api/interpreter")!!
                client.newCall(Request.Builder().url(endpoint).post(FormBody.Builder().add("data",query).build()).build()).execute().use {
                    check(it.isSuccessful)
                    val json = it.body!!.string()
                    JsonParser.parseString(json).asJsonObject.getAsJsonArray("elements") ?: error("Missing OSM elements")
                    file.writeText(json)
                }
            }
        }
        require(file.exists() && System.currentTimeMillis()-file.lastModified()<30*86400000L)
        val elements = JsonParser.parseString(file.readText()).asJsonObject.getAsJsonArray("elements").map { it.asJsonObject }
        val nodes = elements.filter { it["type"].asString=="node" }.associateBy { it["id"].asLong }
        mutableSignals.value = nodes.values.filter { it.getAsJsonObject("tags")?.get("highway")?.asString == "traffic_signals" }.mapNotNull { runCatching { dev.roadlogic.app.Coordinates(it["lat"].asDouble, it["lon"].asDouble) }.getOrNull() }
        val ways = elements.filter { it["type"].asString=="way" }
        routes.associate { route ->
            fun near(id: Long): Boolean {
                val node = nodes[id] ?: return false
                val lat = node["lat"].asDouble; val lon = node["lon"].asDouble
                return route.points.zipWithNext().any { (a,b) ->
                    val scale = cos(lat*PI/180)*111195
                    val x=(b.longitude-a.longitude)*scale; val y=(b.latitude-a.latitude)*111195
                    val px=(lon-a.longitude)*scale; val py=(lat-a.latitude)*111195
                    val f=if(x*x+y*y==0.0) 0.0 else ((px*x+py*y)/(x*x+y*y)).coerceIn(0.0,1.0)
                    hypot(px-f*x,py-f*y)<8
                }
            }
            val matchedWays = ways.filter { w -> val ids=w.getAsJsonArray("nodes").map { it.asLong }; ids.size>=2 && ids.count(::near)>=2 }
            val memberships = matchedWays.flatMap { w -> w.getAsJsonArray("nodes").map { it.asLong to w["id"].asLong } }.groupBy({it.first},{it.second})
            val signals = memberships.keys.filter { id ->
                val tags=nodes[id]?.getAsJsonObject("tags")
                memberships[id].orEmpty().distinct().size >= 3 && near(id) && tags?.get("highway")?.asString=="traffic_signals" && tags.get("traffic_signals:direction")==null && tags.get("traffic_signals:vehicle")==null
            }
            // Only shared OSM node identity is deduplicated; uncertain multi-head junctions cannot drive ranking.
            val roundabouts = matchedWays.filter { it.getAsJsonObject("tags")?.get("junction")?.asString=="roundabout" && it.getAsJsonArray("nodes").first()==it.getAsJsonArray("nodes").last() }
            val uncertain = memberships.keys.count { id -> val t=nodes[id]?.getAsJsonObject("tags"); (t?.get("highway")?.asString=="traffic_signals" && id !in signals) || t?.get("crossing")?.asString=="traffic_signals" || t?.get("traffic_signals:direction")!=null }
            route.id to JunctionAnalysis(signals.size,roundabouts.count { w -> w.getAsJsonArray("nodes").none { it.asLong in signals } },uncertain)
        }
    }
    companion object { private val client=OkHttpClient.Builder().callTimeout(25,java.util.concurrent.TimeUnit.SECONDS).build() }
}
