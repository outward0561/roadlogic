package dev.roadlogic.app.junctions

import android.util.Xml
import dev.roadlogic.app.Coordinates
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream

/** Android's own pull parser, not JVM-specific SAX/Xerces feature switches. */
internal object OsmSignalParser {
    fun parse(xml: ByteArray): List<Coordinates> {
        val parser = Xml.newPullParser()
        // Android's parser does not process DTDs by default. Reject them explicitly below.
        parser.setInput(ByteArrayInputStream(xml), "UTF-8")
        val points = linkedMapOf<Long, Coordinates>()
        var rootSeen = false
        var id: Long? = null
        var position: Coordinates? = null
        var signal = false
        while (true) {
            when (parser.nextToken()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.DOCDECL -> error("OSM response contains an unsupported document declaration")
                XmlPullParser.START_TAG -> {
                    require(parser.name != "remark") { "OSM query returned incomplete data; please retry later" }
                    if (parser.depth == 1) {
                        require(parser.name == "osm") { "Expected an OSM map response" }
                        rootSeen = true
                    }
                    if (parser.depth == 2 && parser.name == "node") {
                        id = parser.getAttributeValue(null, "id")?.toLongOrNull()
                        position = Coordinates.parse(
                            parser.getAttributeValue(null, "lat").orEmpty(),
                            parser.getAttributeValue(null, "lon").orEmpty(),
                        )
                        signal = false
                    } else if (parser.depth == 3 && parser.name == "tag" && id != null) {
                        if (parser.getAttributeValue(null, "k") == "highway" &&
                            parser.getAttributeValue(null, "v") == "traffic_signals") signal = true
                    }
                }
                XmlPullParser.END_TAG -> if (parser.depth == 2 && parser.name == "node") {
                    val nodeId = id
                    val point = position
                    if (signal && nodeId != null && point != null) points[nodeId] = point
                    id = null
                    position = null
                    signal = false
                }
            }
        }
        require(rootSeen) { "Empty OSM map response" }
        return points.values.distinct()
    }
}
