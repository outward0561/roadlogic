package dev.roadlogic.app.junctions

import com.google.gson.JsonObject
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RouteThroughPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Matches signals to the route via a mapped vehicle approach, in travel order. */
internal class OsmRouteJunctions(
    private val nodes: Map<Long, Node>,
    osmWays: Collection<Way>,
    private val completeMappedCoverage: Boolean = false,
) {
    constructor(elements: Iterable<JsonObject>) : this(
        elements.filter { it["type"].asString == "node" }.associate { item ->
            val id = item["id"].asLong
            id to Node(id, Coordinates(item["lat"].asDouble, item["lon"].asDouble), item.getAsJsonObject("tags"))
        },
        elements.filter { it["type"].asString == "way" }.map { item ->
            Way(item["id"].asLong, item.getAsJsonArray("nodes").map { it.asLong }, item.getAsJsonObject("tags"))
        },
    )

    data class Node(val id: Long, val point: Coordinates, val tags: JsonObject?)
    data class Way(val id: Long, val nodes: List<Long>, val tags: JsonObject?) {
        val roadClass: String? get() = tag("highway")
        val roundabout: Boolean get() = tag("junction") == "roundabout"
        val circularJunction: Boolean get() = tag("junction") in setOf("roundabout", "circular")
        val oneWay: Boolean get() = tag("oneway") in setOf("yes", "1", "true", "-1") || circularJunction
        val oneWayReversed: Boolean get() = tag("oneway") == "-1"
        val lanes: Int? get() = (tag("lanes") ?: tag("lanes:both_ways"))?.toDoubleOrNull()?.toInt()?.takeIf { it in 1..12 }
        fun tag(key: String): String? = tags?.get(key)?.takeUnless { it.isJsonNull }?.asString
    }
    private data class Approach(val way: Way, val index: Int)
    private data class RoadArm(val way: Way, val index: Int, val step: Int)
    private data class Movement(val arm: RoadArm, val travelDirection: Int)
    private data class Match(
        val node: Node,
        val metresAlong: Double,
        val pedestrianCrossing: Boolean,
        val approach: SignalApproach?,
    )

    private val ways = osmWays.filter { it.roadClass in VEHICLE_HIGHWAYS }
    private val roadArmsByNode = buildMap<Long, MutableList<RoadArm>> {
        for (way in ways) for ((index, nodeId) in way.nodes.withIndex()) {
            if (index > 0) getOrPut(nodeId) { mutableListOf() }.add(RoadArm(way, index, -1))
            if (index < way.nodes.lastIndex) getOrPut(nodeId) { mutableListOf() }.add(RoadArm(way, index, 1))
        }
    }
    private val junctions = nodes.values.filter { isSignal(it) || it.tag("highway") == "mini_roundabout" }
    private val junctionIds = junctions.mapTo(hashSetOf()) { it.id }
    private val connectedWays = buildMap<Long, MutableList<Approach>> {
        for (way in ways) for ((index, id) in way.nodes.withIndex()) {
            if (id in junctionIds) getOrPut(id) { mutableListOf() }.add(Approach(way, index))
        }
    }

    private val pedestrianAndCyclistNodes = osmWays.asSequence()
        .filter { it.roadClass in NON_VEHICLE_HIGHWAYS }
        .flatMap { it.nodes.asSequence() }
        .filter { it in junctionIds }
        .toSet()

    fun trafficRoadways(): List<TrafficRoadway> = ways.mapNotNull { way ->
        if (way.tag("ref").isNullOrBlank()) return@mapNotNull null
        val coordinates = way.nodes.map { nodes[it]?.point ?: return@mapNotNull null }
            .let { if (way.oneWayReversed) it.reversed() else it }
        if (coordinates.size < 2) null else TrafficRoadway(
            wayId = way.id,
            ref = way.tag("ref"),
            oneWay = way.oneWay,
            coordinates = coordinates,
        )
    }

    fun analyse(route: RoutePlan, checkActive: () -> Unit = {}): JunctionAnalysis {
        val line = RouteLine(route.points)
        val confirmed = mutableListOf<Match>()
        var uncertain = 0
        var miniRoundabouts = 0
        for (node in junctions) {
            checkActive()
            val atNode = line.project(node.point) ?: continue
            if (atNode < MATCH_METRES || atNode > line.length - MATCH_METRES) continue
            val vehicle = node.tag("traffic_signals:vehicle")
            val appliesToVehicles = (vehicle == null || vehicle == "yes") &&
                node.tag("traffic_signals") !in NON_CONTROLLING_SIGNALS
            val direction = node.tag("traffic_signals:direction")
            val approaches = connectedWays[node.id].orEmpty()
            fun approachesFrom(step: Int) = approaches.mapNotNull { (way, index) ->
                SignalApproach(node.id, way.id, forward = step < 0)
                    .takeIf { matchesApproach(line, atNode, way, index, step) }
            }.distinct()
            val forward = approachesFrom(-1)
            val backward = approachesFrom(1)
            val incoming = when (direction) {
                null, "both" -> forward + backward
                "forward" -> forward
                "backward" -> backward
                else -> emptyList()
            }
            if (isSignal(node)) {
                if (appliesToVehicles && incoming.isNotEmpty()) {
                    confirmed += Match(
                        node, atNode, node.tag("crossing") == "traffic_signals" || node.tag("highway") == "crossing",
                        incoming.singleOrNull(),
                    )
                } else if (appliesToVehicles) {
                    val oppositeDirection = when (direction) {
                        "forward" -> backward.isNotEmpty()
                        "backward" -> forward.isNotEmpty()
                        else -> false
                    }
                    val pedestrianOnly = approaches.isEmpty() && node.id in pedestrianAndCyclistNodes
                    if (!oppositeDirection && !pedestrianOnly) uncertain++
                }
            } else if (incoming.isNotEmpty()) {
                miniRoundabouts++
            }
        }

        val groups = mutableListOf<MutableList<Match>>()
        for (signal in confirmed.sortedBy { it.metresAlong }) {
            // Group nearby heads only when a mapped road connects them through this junction.
            val previous = groups.lastOrNull()
            val first = previous?.first()
            if (previous != null && first != null && !first.pedestrianCrossing && !signal.pedestrianCrossing &&
                signal.metresAlong - first.metresAlong <= 30 &&
                connectedWithinJunction(previous.last().node.id, signal.node.id)) {
                previous.add(signal)
            } else {
                groups.add(mutableListOf(signal))
            }
        }
        val passages = groups.map { group ->
            val first = group.first()
            MappedSignal(
                approach = first.approach,
                routeFraction = first.metresAlong / line.length,
                // Valhalla's explicit turn-time credit only applies to highway=traffic_signals nodes.
                valhallaSignalNodes = group.count { it.node.tag("highway") == "traffic_signals" },
            )
        }

        val unsignalisedCircles = ways.count { way ->
            checkActive()
            way.roundabout && way.nodes.size >= 4 && way.nodes.first() == way.nodes.last() &&
                way.nodes.none { id -> nodes[id]?.let(::isSignal) == true } &&
                way.nodes.zipWithNext().any { (first, second) ->
                    followsRingEdge(line, first, second)
                }
        }
        return JunctionAnalysis(passages, miniRoundabouts + unsignalisedCircles, uncertain)
    }

    fun analyseCrossTraffic(
        route: RoutePlan,
        atMillis: Long = System.currentTimeMillis(),
        volumeProvider: CrossTrafficVolumeProvider? = null,
        checkActive: () -> Unit = {},
    ): CrossTrafficRouteAnalysis {
        val line = RouteLine(route.points)
        if (line.length <= MATCH_METRES * 2) return CrossTrafficRouteAnalysis(emptyList(), dataAvailable = false)
        val waitModel = CrossTrafficWaitModel(volumeProvider)
        val south = route.points.minOf { it.latitude } - ROUTE_CORRIDOR_DEGREES
        val north = route.points.maxOf { it.latitude } + ROUTE_CORRIDOR_DEGREES
        val west = route.points.minOf { it.longitude } - ROUTE_CORRIDOR_DEGREES
        val east = route.points.maxOf { it.longitude } + ROUTE_CORRIDOR_DEGREES
        val passages = mutableListOf<CrossTrafficPassage>()
        var uncertain = 0
        var matchedRoadJunctions = 0

        val junctionVisits = sequence {
            for (node in nodes.values) {
                checkActive()
                if (node.point.latitude !in south..north || node.point.longitude !in west..east) continue
                val arms = roadArmsByNode[node.id].orEmpty()
                if (arms.size < 3) continue
                // Local detours may pass the same junction again from another road.
                for (metresAlong in line.visitsAt(node.point)) yield(Triple(node, arms, metresAlong))
            }
        }
        for ((node, nodeArms, atNode) in junctionVisits) {
            val atJunctionMillis = atMillis + (route.realisticDurationSeconds * atNode / line.length * 1_000.0).toLong()
            val arms = nodeArms.distinctBy { Triple(it.way.id, it.index, it.step) }
            if (arms.size < 3) continue

            val incomingArms = arms.filter { matchesRouteArm(line, atNode, it, before = true) }
            val outgoingArms = arms.filter { matchesRouteArm(line, atNode, it, before = false) }
            val incoming = incomingArms.mapNotNull { arm ->
                val direction = -arm.step
                Movement(arm, direction).takeIf { permitsTravel(arm.way, direction) }
            }.distinctBy { it.arm.way.id to it.arm.step }
            val outgoing = outgoingArms.mapNotNull { arm ->
                Movement(arm, arm.step).takeIf { permitsTravel(arm.way, arm.step) }
            }.distinctBy { it.arm.way.id to it.arm.step }

            if (incoming.size != 1 || outgoing.size != 1) {
                if (incomingArms.isNotEmpty() || outgoingArms.isNotEmpty()) uncertain++
                continue
            }
            matchedRoadJunctions++
            val from = incoming.single()
            val to = outgoing.single()
            if (from.arm.way.circularJunction || to.arm.way.circularJunction || node.tag("highway") == "mini_roundabout") continue
            if (controlsMovement(node, from)) continue
            if (hasExplicitTwoStageRefuge(node, from.arm.way, to.arm.way)) continue

            val incomingVector = vectorOutward(from.arm).let { Vector(-it.east, -it.north) }
            val outgoingVector = vectorOutward(to.arm)
            val cross = incomingVector.cross(outgoingVector)
            val dot = incomingVector.dot(outgoingVector)
            val fromClass = from.arm.way.roadClass ?: continue
            val toClass = to.arm.way.roadClass ?: continue
            val fromIsBusy = waitModel.isBusy(from.arm.way.id, fromClass, from.arm.way.lanes, atJunctionMillis, from.arm.way.oneWay)
            val toIsBusy = waitModel.isBusy(to.arm.way.id, toClass, to.arm.way.lanes, atJunctionMillis, to.arm.way.oneWay)

            val fromIsLowerClass = roadHierarchy(fromClass) < roadHierarchy(toClass)
            val crossesOncoming = !to.arm.way.oneWay && permitsTravel(to.arm.way, -to.arm.step)
            val rightFromSideRoad = (fromIsLowerClass || !fromIsBusy) && cross < -MIN_TURN_CROSS && crossesOncoming
            val otherSide = if (rightFromSideRoad) opposingArm(to.arm, from.arm, arms) else null
            // A two-lane tertiary through road can be the main road at this junction even at
            // quiet hours. Check its connected approaches and its class relative to the side road.
            val mappedConnector = toClass == "tertiary" && fromIsLowerClass &&
                (to.arm.way.lanes ?: 0) >= 2 && otherSide != null
            val rightFromMinor = rightFromSideRoad && (toIsBusy || mappedConnector)
            val straightAcrossMain = !fromIsBusy && !toIsBusy && dot > STRAIGHT_DOT &&
                hasOpposingMainRoadFlows(arms, incomingVector, waitModel, atJunctionMillis)
            if (!rightFromMinor && !straightAcrossMain) continue

            val mainArm = if (rightFromMinor) to.arm else {
                arms.filter { arm ->
                    val roadClass = arm.way.roadClass ?: return@filter false
                    val vector = vectorOutward(arm)
                    kotlin.math.abs(vector.east * incomingVector.north - vector.north * incomingVector.east) >= MAIN_ROAD_CROSS_ANGLE &&
                    waitModel.isBusy(arm.way.id, roadClass, arm.way.lanes, atJunctionMillis, arm.way.oneWay)
                }.maxByOrNull { arm -> waitModel.estimate(
                    arm.way.id, arm.way.roadClass!!, arm.way.lanes, atJunctionMillis, STRAIGHT_GAP_SECONDS, arm.way.oneWay,
                ).waitSeconds } ?: continue
            }
            val roadClass = mainArm.way.roadClass ?: continue
            val oneWay = mainArm.way.oneWay
            val estimate = waitModel.estimate(
                mainArm.way.id,
                roadClass,
                mainArm.way.lanes,
                atJunctionMillis,
                if (rightFromMinor) RIGHT_TURN_GAP_SECONDS else STRAIGHT_GAP_SECONDS,
                oneWay,
            )
            if (!rightFromMinor && estimate.waitSeconds < MIN_EXPECTED_WAIT_SECONDS) continue
            val routeFraction = atNode / line.length
            val kind = if (rightFromMinor) CrossTrafficManoeuvre.RIGHT_FROM_MINOR else CrossTrafficManoeuvre.STRAIGHT_ACROSS_BUSY_ROAD
            val genericTurnCredit = if (rightFromMinor) VALHALLA_GENERIC_TURN_SECONDS else 0.0
            val passage = CrossTrafficPassage(
                nodeId = node.id,
                manoeuvre = kind,
                mainRoadClass = roadClass,
                lanes = mainArm.way.lanes,
                routeFraction = routeFraction,
                expectedWaitSeconds = estimate.waitSeconds,
                additionalSeconds = (estimate.waitSeconds - genericTurnCredit).coerceAtLeast(0.0),
                trafficSource = estimate.source,
                confidence = if (estimate.hasMeasuredFlow) CrossTrafficConfidence.MAPPED_TOPOLOGY_WITH_FLOW_DATA
                    else CrossTrafficConfidence.MAPPED_ROAD_TOPOLOGY,
                leftTurnExit = if (rightFromMinor) otherSide?.let { leftTurnExit(it, incomingVector) } else null,
            )
            passages += passage
        }

        return CrossTrafficRouteAnalysis(
            passages = passages.sortedBy { it.routeFraction },
            uncertainJunctions = uncertain,
            dataAvailable = matchedRoadJunctions > 0 || (completeMappedCoverage && uncertain == 0),
        )
    }

    private fun opposingArm(outgoing: RoadArm, incoming: RoadArm, arms: List<RoadArm>): RoadArm? {
        val heading = vectorOutward(outgoing)
        val road = outgoing.way
        val roadRef = road.tag("ref")
        return arms.asSequence()
            .filter { it != incoming && it != outgoing && !it.way.oneWay }
            .filter { arm ->
                val otherRef = arm.way.tag("ref")
                arm.way.roadClass == road.roadClass && (roadRef == null || otherRef == null || roadRef == otherRef) &&
                    permitsTravel(arm.way, arm.step) && permitsTravel(arm.way, -arm.step)
            }
            .filter { heading.dot(vectorOutward(it)) < OPPOSING_ARM_DOT }
            .minWithOrNull(compareBy<RoadArm> { it.way.id != road.id }.thenBy { heading.dot(vectorOutward(it)) })
    }

    private fun leftTurnExit(arm: RoadArm, incoming: Vector): RouteThroughPoint? {
        if (incoming.cross(vectorOutward(arm)) <= MIN_TURN_CROSS) return null
        val before = pointAlongArm(arm, THROUGH_SAMPLE_METRES - 4.0, THROUGH_SAMPLE_METRES - 4.0) ?: return null
        val point = pointAlongArm(arm, THROUGH_SAMPLE_METRES, THROUGH_SAMPLE_METRES) ?: return null
        val east = (point.longitude - before.longitude) * cos(Math.toRadians(point.latitude))
        val north = point.latitude - before.latitude
        if (east == 0.0 && north == 0.0) return null
        val heading = Math.toDegrees(atan2(east, north)).roundToInt()
        return RouteThroughPoint(point, Math.floorMod(heading, 360))
    }

    private fun roadHierarchy(roadClass: String): Int = when (roadClass) {
        "motorway", "trunk" -> 5
        "primary" -> 4
        "secondary" -> 3
        "tertiary" -> 2
        "unclassified", "residential", "living_street", "service" -> 1
        else -> 0
    }

    private fun hasOpposingMainRoadFlows(
        arms: List<RoadArm>,
        routeHeading: Vector,
        model: CrossTrafficWaitModel,
        atMillis: Long,
    ): Boolean {
        val approaches = arms.filter { arm ->
            val roadClass = arm.way.roadClass ?: return@filter false
            val perpendicular = kotlin.math.abs(vectorOutward(arm).dot(routeHeading)) < MAIN_ROAD_AXIS_DOT
            perpendicular && model.isBusy(arm.way.id, roadClass, arm.way.lanes, atMillis, arm.way.oneWay) &&
                permitsTravel(arm.way, -arm.step)
        }
        return approaches.any { first -> approaches.any { second ->
            first.way.id == second.way.id && first.index == second.index && first.step != second.step &&
                vectorOutward(first).dot(vectorOutward(second)) < OPPOSING_ARM_DOT
        } }
    }

    private fun controlsMovement(node: Node, incoming: Movement): Boolean {
        val way = incoming.arm.way
        val junctionIndex = incoming.arm.index
        if (way.nodes[junctionIndex] == node.id && isControllingVehicleSignal(node) &&
            signalAppliesToDirection(node, incoming.travelDirection)) return true
        return way.nodes.withIndex().any { (signalIndex, id) ->
            val signal = nodes[id] ?: return@any false
            if (!isControllingVehicleSignal(signal)) return@any false
            val indicesBetween = signalIndex - junctionIndex
            if (indicesBetween == 0 || indicesBetween.sign != incoming.arm.step) return@any false
            val distance = (minOf(signalIndex, junctionIndex) until maxOf(signalIndex, junctionIndex))
                .sumOf { index ->
                    val start = nodes[way.nodes[index]]?.point ?: return@any false
                    val end = nodes[way.nodes[index + 1]]?.point ?: return@any false
                    metres(start, end)
                }
            distance <= SIGNAL_APPROACH_MAX_METRES && signalAppliesToDirection(signal, incoming.travelDirection)
        }
    }

    private fun signalAppliesToDirection(signal: Node, travelDirection: Int): Boolean = when (signal.tag("traffic_signals:direction")) {
        null, "both" -> true
        "forward" -> travelDirection > 0
        "backward" -> travelDirection < 0
        else -> false
    }

    private fun isControllingVehicleSignal(node: Node): Boolean {
        val junctionSignal = node.tag("highway") == "traffic_signals"
        val crossingOnly = node.tag("highway") == "crossing" || node.tag("crossing") == "traffic_signals"
        val signal = junctionSignal || crossingOnly
        return signal && node.tag("traffic_signals:vehicle") != "no" &&
            (junctionSignal || !crossingOnly || node.tag("traffic_signals:vehicle") == "yes") &&
            node.tag("traffic_signals") !in NON_CONTROLLING_SIGNALS &&
            node.tag("crossing") !in NON_CONTROLLING_SIGNALS
    }

    private fun hasExplicitTwoStageRefuge(node: Node, incoming: Way, outgoing: Way): Boolean =
        node.tag("vehicle:central_reservation") == "yes" || node.tag("central_reservation") == "yes" ||
            node.tag("median") in setOf("yes", "wide", "vehicle") ||
            (node.tag("traffic_calming") == "island" && node.tag("motor_vehicle") == "yes") ||
            incoming.tag("central_reservation") == "yes" || outgoing.tag("central_reservation") == "yes" ||
            incoming.tag("dual_carriageway") == "yes" || outgoing.tag("dual_carriageway") == "yes"

    private fun matchesRouteArm(line: RouteLine, atNode: Double, arm: RoadArm, before: Boolean): Boolean {
        val point = pointAlongArm(arm) ?: return false
        val range = if (before) atNode - ARM_MATCH_RADIUS_METRES..atNode - MATCH_METRES - 1
            else atNode + MATCH_METRES + 1..atNode + ARM_MATCH_RADIUS_METRES
        return line.project(point, range.start.coerceAtLeast(0.0), range.endInclusive.coerceAtMost(line.length)) != null
    }

    private fun pointAlongArm(
        arm: RoadArm,
        sampleMetres: Double = ARM_SAMPLE_METRES,
        minimumMetres: Double = MIN_ARM_SAMPLE_METRES,
    ): Coordinates? {
        var index = arm.index
        var current = nodes[arm.way.nodes[index]]?.point ?: return null
        var remaining = sampleMetres
        while (index + arm.step in arm.way.nodes.indices) {
            val next = nodes[arm.way.nodes[index + arm.step]]?.point ?: return null
            val length = metres(current, next)
            if (length >= remaining) return interpolate(current, next, remaining / length)
            remaining -= length
            current = next
            index += arm.step
        }
        return current.takeIf { sampleMetres - remaining >= minimumMetres }
    }

    private fun permitsTravel(way: Way, direction: Int): Boolean {
        val vehicleAccess = way.tag("motorcar") ?: way.tag("motor_vehicle") ?: way.tag("vehicle") ?: way.tag("access")
        if (vehicleAccess in setOf("no", "private")) return false
        return when {
            !way.oneWay -> true
            way.oneWayReversed -> direction < 0
            else -> direction > 0
        }
    }

    private fun vectorOutward(arm: RoadArm): Vector {
        val here = nodes[arm.way.nodes[arm.index]]?.point ?: return Vector(0.0, 0.0)
        val point = pointAlongArm(arm) ?: return Vector(0.0, 0.0)
        val latitude = Math.toRadians((here.latitude + point.latitude) / 2)
        val east = (point.longitude - here.longitude) * cos(latitude) * DEGREES_TO_METRES
        val north = (point.latitude - here.latitude) * DEGREES_TO_METRES
        val length = kotlin.math.hypot(east, north).coerceAtLeast(1e-9)
        return Vector(east / length, north / length)
    }

    private data class Vector(val east: Double, val north: Double) {
        fun dot(other: Vector) = east * other.east + north * other.north
        fun cross(other: Vector) = east * other.north - north * other.east
    }

    private val Int.sign: Int get() = when { this < 0 -> -1; this > 0 -> 1; else -> 0 }

    private fun connectedWithinJunction(first: Long, second: Long): Boolean =
        connectedWays[first].orEmpty().any { (way, index) ->
            listOf(-1, 1).any direction@{ step ->
                var current = index
                var distance = 0.0
                while (current + step in way.nodes.indices && distance <= 30.0) {
                    val from = nodes[way.nodes[current]] ?: break
                    current += step
                    val to = nodes[way.nodes[current]] ?: break
                    distance += metres(from.point, to.point)
                    if (to.id == second && distance <= 30.0) return@direction true
                }
                false
            }
        }

    private fun matchesApproach(line: RouteLine, atNode: Double, way: Way, index: Int, step: Int): Boolean {
        var point = nodes[way.nodes[index]]?.point ?: return false
        var distance = 0.0
        var nextIndex = index + step
        while (nextIndex in way.nodes.indices && distance < APPROACH_METRES) {
            val next = nodes[way.nodes[nextIndex]]?.point ?: break
            val length = metres(point, next)
            if (distance + length >= APPROACH_METRES) {
                point = interpolate(point, next, (APPROACH_METRES - distance) / length)
                distance = APPROACH_METRES
                break
            }
            point = next
            distance += length
            nextIndex += step
        }
        if (distance < 12.0) return false
        val expected = atNode - distance
        return line.project(point, expected - 9, minOf(expected + 9, atNode - 8)) != null
    }

    private fun followsRingEdge(line: RouteLine, first: Long, second: Long): Boolean {
        val a = nodes[first]?.point ?: return false
        val b = nodes[second]?.point ?: return false
        val length = metres(a, b)
        if (length < 8.0) return false
        val start = line.project(a) ?: return false
        val end = line.project(b, start + length - 6, start + length + 6) ?: return false
        return line.project(interpolate(a, b, 0.5), start, end) != null
    }

    private fun Node.tag(key: String): String? = tags?.get(key)?.asString

    private fun isSignal(node: Node): Boolean =
        node.tag("highway") == "traffic_signals" || node.tag("crossing") == "traffic_signals"

    private class RouteLine(points: List<Coordinates>) {
        private data class Segment(val start: Coordinates, val end: Coordinates, val length: Double, val offset: Double)
        private val segments = buildList {
            var offset = 0.0
            for (index in 0 until points.lastIndex) {
                val start = points[index]
                val end = points[index + 1]
                val length = metres(start, end)
                if (length > 0) add(Segment(start, end, length, offset))
                offset += length
            }
        }
        val length = segments.lastOrNull()?.let { it.offset + it.length } ?: 0.0

        fun project(point: Coordinates, earliest: Double = 0.0, latest: Double = length): Double? {
            var closest = MATCH_METRES * MATCH_METRES
            var result: Double? = null
            forEachProjection(point, earliest, latest) { along, squared ->
                if (squared < closest) {
                    closest = squared
                    result = along
                }
            }
            return result
        }

        fun visitsAt(point: Coordinates): List<Double> = buildList {
            var previous = Double.NEGATIVE_INFINITY
            var closest = Double.POSITIVE_INFINITY
            var bestAlong = 0.0
            forEachProjection(point, MATCH_METRES + 4, length - MATCH_METRES - 4) { along, squared ->
                if (along - previous > MATCH_METRES * 2) {
                    if (closest.isFinite()) add(bestAlong)
                    closest = Double.POSITIVE_INFINITY
                }
                if (squared < closest) {
                    closest = squared
                    bestAlong = along
                }
                previous = along
            }
            if (closest.isFinite()) add(bestAlong)
        }

        private inline fun forEachProjection(
            point: Coordinates,
            earliest: Double,
            latest: Double,
            match: (along: Double, squaredDistance: Double) -> Unit,
        ) {
            val lngScale = cos(Math.toRadians(point.latitude)) * DEGREES_TO_METRES
            for ((a, b, length, offset) in segments) {
                if (offset > latest) break
                if (offset + length < earliest) continue
                if (point.latitude < minOf(a.latitude, b.latitude) - LATITUDE_TOLERANCE ||
                    point.latitude > maxOf(a.latitude, b.latitude) + LATITUDE_TOLERANCE) continue
                val x = (b.longitude - a.longitude) * lngScale
                val y = (b.latitude - a.latitude) * DEGREES_TO_METRES
                val px = (point.longitude - a.longitude) * lngScale
                val py = (point.latitude - a.latitude) * DEGREES_TO_METRES
                val fraction = ((px * x + py * y) / (x * x + y * y)).coerceIn(0.0, 1.0)
                val along = offset + fraction * length
                if (along < earliest || along > latest) continue
                val dx = px - fraction * x
                val dy = py - fraction * y
                val squared = dx * dx + dy * dy
                if (squared < MATCH_METRES * MATCH_METRES) match(along, squared)
            }
        }
    }

    private companion object {
        const val DEGREES_TO_METRES = 111_195.0
        const val MATCH_METRES = 6.0
        const val LATITUDE_TOLERANCE = MATCH_METRES / DEGREES_TO_METRES
        const val APPROACH_METRES = 20.0
        const val ARM_SAMPLE_METRES = 18.0
        const val THROUGH_SAMPLE_METRES = 32.0
        const val MIN_ARM_SAMPLE_METRES = 8.0
        const val ARM_MATCH_RADIUS_METRES = 45.0
        const val SIGNAL_APPROACH_MAX_METRES = 45.0
        const val ROUTE_CORRIDOR_DEGREES = 0.002
        const val MIN_TURN_CROSS = 0.30
        const val STRAIGHT_DOT = 0.866
        const val MAIN_ROAD_AXIS_DOT = 0.45
        const val OPPOSING_ARM_DOT = -0.7
        const val MAIN_ROAD_CROSS_ANGLE = 0.70
        const val RIGHT_TURN_GAP_SECONDS = 7.5
        const val STRAIGHT_GAP_SECONDS = 10.0
        const val MIN_EXPECTED_WAIT_SECONDS = 4.0
        const val VALHALLA_GENERIC_TURN_SECONDS = 7.5
        val VEHICLE_HIGHWAYS = setOf(
            "motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential",
            "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link",
            "service", "living_street", "road", "track",
        )
        val NON_VEHICLE_HIGHWAYS = setOf("footway", "pedestrian", "cycleway", "steps", "path", "bridleway")
        val NON_CONTROLLING_SIGNALS = setOf("blinker", "warning", "pedestrian", "cyclist")

        fun metres(a: Coordinates, b: Coordinates): Double = DEGREES_TO_METRES * hypot(
            (b.longitude - a.longitude) * cos(Math.toRadians((a.latitude + b.latitude) / 2)),
            b.latitude - a.latitude,
        )

        fun interpolate(a: Coordinates, b: Coordinates, fraction: Double) = Coordinates(
            a.latitude + (b.latitude - a.latitude) * fraction,
            a.longitude + (b.longitude - a.longitude) * fraction,
        )
    }
}
