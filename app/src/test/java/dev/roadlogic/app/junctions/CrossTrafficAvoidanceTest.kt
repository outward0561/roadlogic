package dev.roadlogic.app.junctions

import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RoutingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class CrossTrafficAvoidanceTest {
    private val centre = Coordinates(52.0, -1.0)
    private val west = Coordinates(52.0, -1.0008)
    private val east = Coordinates(52.0, -0.9992)
    private val south = Coordinates(51.9992, -1.0)
    private val north = Coordinates(52.0008, -1.0)

    private fun route(id: String, points: List<Coordinates>, duration: Double = 600.0) =
        RoutePlan(id, points, emptyList(), 1_000.0, duration, usesStockValhallaSpeeds = true)

    private fun network(
        mainClass: String = "secondary",
        mainTags: String = "",
        minorClass: String = "residential",
        middleNodeTags: String = "",
        mainNodes: String = "[1,2,3]",
        minorNodes: String = "[4,2,5]",
    ) = OsmRouteJunctions(JsonParser.parseString("""
        [
          {"type":"node","id":1,"lat":${west.latitude},"lon":${west.longitude}},
          {"type":"node","id":2,"lat":${centre.latitude},"lon":${centre.longitude}$middleNodeTags},
          {"type":"node","id":3,"lat":${east.latitude},"lon":${east.longitude}},
          {"type":"node","id":4,"lat":${south.latitude},"lon":${south.longitude}},
          {"type":"node","id":5,"lat":${north.latitude},"lon":${north.longitude}},
          {"type":"way","id":10,"nodes":$mainNodes,"tags":{"highway":"$mainClass"$mainTags}},
          {"type":"way","id":20,"nodes":$minorNodes,"tags":{"highway":"$minorClass"}}
        ]
    """.trimIndent()).asJsonArray.map { it.asJsonObject })

    @Test fun rightTurnFromMinorOntoBusyTwoWayMainRoadIsEstimated() {
        val analysis = network().analyseCrossTraffic(route("right", listOf(south, centre, east)), atMillis = weekdayMorning())
        assertEquals(1, analysis.junctionCount)
        assertEquals(CrossTrafficManoeuvre.RIGHT_FROM_MINOR, analysis.passages.single().manoeuvre)
        assertEquals("secondary", analysis.passages.single().mainRoadClass)
        assertTrue(analysis.passages.single().expectedWaitSeconds > 4.0)
        assertTrue(analysis.passages.single().routeFraction in 0.0..1.0)
    }

    @Test fun rightTurnIsDetectedWhenMainRoadIsSplitIntoSeparateOsmWaysAtTheJunction() {
        // OSM commonly splits a road at an intersection, so the eastbound route arm and its
        // opposing traffic may not share a way ID with the westbound arm.
        val split = OsmRouteJunctions(JsonParser.parseString("""
            [
              {"type":"node","id":1,"lat":${west.latitude},"lon":${west.longitude}},
              {"type":"node","id":2,"lat":${centre.latitude},"lon":${centre.longitude}},
              {"type":"node","id":3,"lat":${east.latitude},"lon":${east.longitude}},
              {"type":"node","id":4,"lat":${south.latitude},"lon":${south.longitude}},
              {"type":"node","id":5,"lat":${north.latitude},"lon":${north.longitude}},
              {"type":"way","id":10,"nodes":[1,2],"tags":{"highway":"secondary","ref":"B4114"}},
              {"type":"way","id":11,"nodes":[2,3],"tags":{"highway":"secondary","ref":"B4114"}},
              {"type":"way","id":20,"nodes":[4,2,5],"tags":{"highway":"residential"}}
            ]
        """.trimIndent()).asJsonArray.map { it.asJsonObject })

        val analysis = split.analyseCrossTraffic(
            route("split-road", listOf(south, centre, east)), atMillis = weekdayNight(),
        )

        assertEquals(1, analysis.junctionCount)
        assertEquals(CrossTrafficManoeuvre.RIGHT_FROM_MINOR, analysis.passages.single().manoeuvre)
    }

    @Test fun straightCrossingOfTwoWayMainRoadIsEstimatedEvenOnOneContinuousMinorWay() {
        val analysis = network().analyseCrossTraffic(route("straight", listOf(south, centre, north)), atMillis = weekdayMorning())
        assertEquals(1, analysis.junctionCount)
        assertEquals(CrossTrafficManoeuvre.STRAIGHT_ACROSS_BUSY_ROAD, analysis.passages.single().manoeuvre)
    }

    @Test fun quietHoursStillIdentifyTheTwoLaneThroughRoadAndItsInboundApproach() {
        val atNight = ZonedDateTime.of(2026, 11, 27, 23, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        val data = network(mainClass = "tertiary", mainTags = ",\"lanes\":\"2\"")
        val analysis = data.analyseCrossTraffic(route("right", listOf(south, centre, east)), atMillis = atNight)
        val crossing = analysis.passages.single()

        assertEquals(CrossTrafficManoeuvre.RIGHT_FROM_MINOR, crossing.manoeuvre)
        assertTrue(crossing.expectedWaitSeconds in 0.0..4.0)
        assertEquals(0.0, crossing.additionalSeconds, 0.0)
        val approach = requireNotNull(crossing.avoidApproach)
        assertEquals(centre.longitude, approach.longitude, 1e-8)
        assertTrue(approach.latitude > south.latitude && approach.latitude < centre.latitude)

        val noContinuation = network(mainClass = "tertiary", mainTags = ",\"lanes\":\"2\"", mainNodes = "[2,3]")
        assertEquals(0, noContinuation.analyseCrossTraffic(
            route("right", listOf(south, centre, east)), atMillis = atNight,
        ).junctionCount)
    }

    @Test fun aLeftTurnAtTheFirstVisitDoesNotHideARightTurnOnTheSecondVisit() {
        val around = Coordinates(south.latitude, west.longitude)
        val analysis = network().analyseCrossTraffic(
            route("loop", listOf(south, centre, west, around, south, centre, east)), atMillis = weekdayMorning(),
        )

        val crossing = analysis.passages.single()
        assertEquals(CrossTrafficManoeuvre.RIGHT_FROM_MINOR, crossing.manoeuvre)
        assertTrue(crossing.routeFraction > 0.5)
    }

    @Test fun mainRoadRightIntoSideRoadIsExempt() {
        val analysis = network().analyseCrossTraffic(route("into-side", listOf(west, centre, south)), atMillis = weekdayMorning())
        assertEquals(0, analysis.junctionCount)
    }

    @Test fun oneWayMainRoadExitIsExempt() {
        val analysis = network(mainTags = ",\"oneway\":\"yes\"")
            .analyseCrossTraffic(route("oneway", listOf(south, centre, east)), atMillis = weekdayMorning())
        assertEquals(0, analysis.junctionCount)
    }

    @Test fun signalsControlAndExemptTheMappedApproach() {
        val controlled = network(middleNodeTags = ",\"tags\":{\"highway\":\"traffic_signals\"}")
            .analyseCrossTraffic(route("controlled", listOf(south, centre, east)), atMillis = weekdayMorning())
        assertEquals(0, controlled.junctionCount)

        val pedestrianOnly = network(middleNodeTags = ",\"tags\":{\"highway\":\"traffic_signals\",\"traffic_signals:vehicle\":\"no\"}")
            .analyseCrossTraffic(route("pedestrian", listOf(south, centre, east)), atMillis = weekdayMorning())
        assertEquals(1, pedestrianOnly.junctionCount)

        val oppositeDirectionOnly = network(
            middleNodeTags = ",\"tags\":{\"highway\":\"traffic_signals\",\"traffic_signals:direction\":\"backward\"}",
        ).analyseCrossTraffic(route("opposite-signal", listOf(south, centre, east)), atMillis = weekdayMorning())
        assertEquals(1, oppositeDirectionOnly.junctionCount)
    }

    @Test fun roundaboutAndQuietResidentialRoadsAreNotMarkedBusy() {
        val residential = network(mainClass = "residential", minorClass = "residential")
            .analyseCrossTraffic(route("quiet", listOf(south, centre, east)), atMillis = weekdayMorning())
        assertEquals(0, residential.junctionCount)

        val circle = network(mainClass = "secondary", middleNodeTags = ",\"tags\":{\"highway\":\"mini_roundabout\"}")
            .analyseCrossTraffic(route("roundabout", listOf(south, centre, east)), atMillis = weekdayMorning())
        assertEquals(0, circle.junctionCount)

        val mappedCircular = network(mainTags = ",\"junction\":\"circular\"")
            .analyseCrossTraffic(route("circular", listOf(south, centre, east)), atMillis = weekdayMorning())
        assertEquals(0, mappedCircular.junctionCount)
    }

    @Test fun staggeredLeftOntoMainThenRightIntoSideRoadIsExempt() {
        val a = Coordinates(52.0, -1.0012)
        val b = Coordinates(52.0, -1.0)
        val southB = Coordinates(51.9992, -1.0)
        val northA = Coordinates(52.0008, -1.0012)
        val data = OsmRouteJunctions(JsonParser.parseString("""
            [
              {"type":"node","id":1,"lat":52.0,"lon":-1.0024},
              {"type":"node","id":2,"lat":${a.latitude},"lon":${a.longitude}},
              {"type":"node","id":3,"lat":${b.latitude},"lon":${b.longitude}},
              {"type":"node","id":4,"lat":52.0,"lon":-0.9988},
              {"type":"node","id":5,"lat":${southB.latitude},"lon":${southB.longitude}},
              {"type":"node","id":6,"lat":${northA.latitude},"lon":${northA.longitude}},
              {"type":"way","id":10,"nodes":[1,2,3,4],"tags":{"highway":"secondary"}},
              {"type":"way","id":20,"nodes":[5,3],"tags":{"highway":"residential"}},
              {"type":"way","id":30,"nodes":[2,6],"tags":{"highway":"residential"}}
            ]
        """.trimIndent()).asJsonArray.map { it.asJsonObject })
        val analysis = data.analyseCrossTraffic(route("staggered", listOf(southB, b, a, northA)), weekdayMorning())
        assertEquals(0, analysis.junctionCount)
    }

    @Test fun mappedCentralReservationAllowsAStagedCrossing() {
        val refuge = network(middleNodeTags = ",\"tags\":{\"central_reservation\":\"yes\"}")
            .analyseCrossTraffic(route("staged", listOf(south, centre, east)), atMillis = weekdayMorning())
        assertEquals(0, refuge.junctionCount)
    }

    @Test fun missingRouteTopologyIsMarkedUnavailableRatherThanCountedAsClear() {
        val outside = route("outside", listOf(Coordinates(53.0, -1.0), Coordinates(53.001, -1.0)))
        val analysis = network().analyseCrossTraffic(outside, atMillis = weekdayMorning())
        assertFalse(analysis.dataAvailable)
    }

    @Test fun rushHourIncreasesTheFallbackWaitAndMeasuredResidentialFlowIsRequired() {
        val model = CrossTrafficWaitModel(zone = ZoneId.of("Europe/London"))
        val rush = model.estimate(1, "primary", 2, weekdayMorning(), 7.5, oneWay = false)
        val night = model.estimate(1, "primary", 2, weekdayNight(), 7.5, oneWay = false)
        assertTrue(rush.waitSeconds > night.waitSeconds)
        assertTrue(model.isBusy(10, "secondary", 2, weekdayNight(), oneWay = false))

        assertFalse(model.isBusy(9, "residential", 2, weekdayMorning(), oneWay = false))
        val observed = CrossTrafficWaitModel(
            CrossTrafficVolumeProvider { id, at ->
                if (id == 9L) CrossTrafficVolume(1_300.0, 1_300.0, at, TrafficVolumeKind.LIVE, "test sensor") else null
            },
            ZoneId.of("Europe/London"),
        )
        assertTrue(observed.isBusy(9, "residential", 2, weekdayMorning(), oneWay = false))
    }

    @Test fun freshHistoricalVolumeIsUsedAndStaleLiveVolumeFallsBack() {
        val at = weekdayMorning()
        val historical = CrossTrafficWaitModel(
            CrossTrafficVolumeProvider { id, _ ->
                if (id == 10L) CrossTrafficVolume(800.0, 700.0, at - 3 * 86_400_000L, TrafficVolumeKind.HISTORICAL, "licensed historic feed") else null
            },
            ZoneId.of("Europe/London"),
        ).estimate(10, "secondary", 2, at, 7.5, oneWay = false)
        assertEquals("licensed historic feed", historical.source)
        assertTrue(historical.hasMeasuredFlow)

        val stale = CrossTrafficWaitModel(
            CrossTrafficVolumeProvider { _, _ -> CrossTrafficVolume(7_000.0, 7_000.0, at - 20 * 60_000L, TrafficVolumeKind.LIVE, "stale feed") },
            ZoneId.of("Europe/London"),
        ).estimate(10, "secondary", 2, at, 7.5, oneWay = false)
        assertFalse(stale.hasMeasuredFlow)
        assertEquals("road class, lane count and local time estimate", stale.source)
    }

    @Test fun strictDetourCapUsesExpectedCrossingWaitAndKeepsBaselineWhenExceeded() {
        val baseline = route("base", listOf(south, centre, east), 1_000.0).copy(
            crossTraffic = analysis(1, 150.0, 142.5),
        )
        val exactlyAtLimit = route("six", listOf(west, east), 1_502.5).copy(
            crossTraffic = analysis(0, 0.0, 0.0),
        )
        val overLimit = route("over", listOf(west, north), 1_502.51).copy(
            crossTraffic = analysis(0, 0.0, 0.0),
        )
        val ranked = CrossTrafficSelector.rank(
            listOf(baseline, exactlyAtLimit, overLimit),
            mapOf(baseline.id to baseline.crossTraffic!!, exactlyAtLimit.id to exactlyAtLimit.crossTraffic!!, overLimit.id to overLimit.crossTraffic!!),
            CrossTrafficSettings(maximumExtraMinutes = 6),
            roundaboutsByRoute = mapOf(overLimit.id to 20),
            preferRoundabouts = true,
        )
        assertEquals("six", ranked.first().id)
        assertFalse(ranked.any { it.id == "over" })
        assertEquals(1_502.5, ranked.first().estimatedDurationSeconds, 0.0)
        assertEquals(360.0, ranked.first().crossTraffic!!.detourFromStandardSeconds!!, 0.0)
    }

    @Test fun rightTurnAvoidanceKeepsStandardWhenOnlyBetterOptionExceedsConfiguredLimit() {
        val baseline = route("base", listOf(south, centre, east), 1_000.0).copy(crossTraffic = analysis(1, 60.0, 52.5))
        val distant = route("distant", listOf(west, east), 1_420.0).copy(crossTraffic = analysis(0, 0.0, 0.0))
        val ranked = CrossTrafficSelector.rank(
            listOf(baseline, distant),
            mapOf(baseline.id to baseline.crossTraffic!!, distant.id to distant.crossTraffic!!),
            CrossTrafficSettings(maximumExtraMinutes = 6),
        )
        assertEquals("base", ranked.first().id)
    }

    @Test fun prefersACleanRouteOverAForcedReturnWithinTheTimeLimit() {
        val looping = route("loop", listOf(south, centre, west, centre, east))
        val direct = route("direct", listOf(south, centre, east), 630.0)
        val data = network()
        val analyses = listOf(looping, direct).associate { it.id to data.analyseCrossTraffic(it, weekdayMorning()) }
        val ranked = CrossTrafficSelector.rank(listOf(looping, direct), analyses, CrossTrafficSettings())
        assertEquals("direct", ranked.first().id)
        val far = direct.copy(durationSeconds = 1_500.0)
        assertEquals("loop", CrossTrafficSelector.rank(listOf(looping, far), analyses, CrossTrafficSettings()).first().id)
    }

    @Test fun roundaboutAlternativeReplacesMappedRightTurnWithinTheDetourLimit() {
        val rightTurn = route("right-turn", listOf(south, centre, east), 1_000.0)
        val roundabout = route("roundabout", listOf(west, north, east), 1_120.0)
        val analyses = mapOf(
            rightTurn.id to analysis(1, expected = 70.0, additional = 62.5),
            roundabout.id to analysis(0, expected = 0.0, additional = 0.0),
        )

        val ranked = CrossTrafficSelector.rank(
            routes = listOf(rightTurn, roundabout),
            analyses = analyses,
            settings = CrossTrafficSettings(maximumExtraMinutes = 6),
            standard = listOf(rightTurn),
            roundaboutsByRoute = mapOf(roundabout.id to 1),
            preferRoundabouts = true,
        )

        assertEquals("roundabout", ranked.first().id)
        assertEquals(1_120.0, ranked.first().estimatedDurationSeconds, 0.0)
        assertTrue(ranked.first().selectionReason.contains("avoid 1 mapped busy-road crossing"))
        assertTrue(ranked.first().selectionReason.contains("unsignalised roundabout"))
    }

    @Test fun everyOfferedAlternativeHasTheFewestVerifiedCrossings() {
        val baseline = route("base", listOf(south, centre, east), 1_000.0)
        val safe = route("safe", listOf(west, north, east), 1_020.0)
        val otherSafe = route("other-safe", listOf(west, south, north), 1_025.0)
        val incomplete = route("unknown", listOf(west, south, east), 1_030.0)
        val unknownPartialData = analysis(1, expected = 90.0, additional = 82.5).copy(dataAvailable = false)
        val ranked = CrossTrafficSelector.rank(
            routes = listOf(baseline, safe, otherSafe, incomplete),
            analyses = mapOf(
                baseline.id to analysis(1, expected = 60.0, additional = 52.5),
                safe.id to analysis(0, expected = 0.0, additional = 0.0),
                otherSafe.id to analysis(0, expected = 0.0, additional = 0.0),
                incomplete.id to unknownPartialData,
            ),
            settings = CrossTrafficSettings(),
            standard = listOf(baseline),
        )

        assertEquals(listOf("safe", "other-safe"), ranked.map { it.id })
        assertTrue(ranked.all { it.crossTraffic?.dataAvailable == true && it.crossTraffic.junctionCount == 0 })
    }

    @Test fun fewerMatchedCrossingsOutrankAnUnrelatedUncertainJunctionOrRoundaboutBonus() {
        val baseline = route("base", listOf(south, centre, east), 1_000.0)
        val safer = route("detour", listOf(west, north, east), 1_240.0)
        val ranked = CrossTrafficSelector.rank(
            listOf(baseline, safer),
            mapOf(
                baseline.id to analysis(2, expected = 8.0, additional = 0.0),
                safer.id to analysis(0, expected = 0.0, additional = 0.0).copy(uncertainJunctions = 1),
            ),
            CrossTrafficSettings(),
            standard = listOf(baseline),
            roundaboutsByRoute = mapOf(baseline.id to 5),
            preferRoundabouts = true,
        )

        assertEquals(safer.id, ranked.first().id)
        assertEquals(240.0, ranked.first().crossTraffic!!.detourFromStandardSeconds!!, 0.0)
    }

    @Test fun unverifiedBaselineIsKeptInsteadOfTreatingItAsZeroRisk() {
        val baseline = route("base", listOf(south, centre, east), 1_000.0)
        val apparentlyClear = route("clear", listOf(west, north, east), 1_030.0)
        val ranked = CrossTrafficSelector.rank(
            routes = listOf(baseline, apparentlyClear),
            analyses = mapOf(
                baseline.id to analysis(1, expected = 60.0, additional = 52.5).copy(dataAvailable = false),
                apparentlyClear.id to analysis(0, expected = 0.0, additional = 0.0),
            ),
            settings = CrossTrafficSettings(),
            standard = listOf(baseline),
        )

        assertEquals("base", ranked.first().id)
        assertTrue(ranked.first().selectionReason.contains("could not verify"))
        assertEquals(null, ranked.first().crossTraffic)
    }

    @Test fun roundaboutPreferenceIsSmallAndCanBeDisabled() {
        val baseline = route("base", listOf(south, centre, east), 1_000.0)
        val roundabout = route("roundabout", listOf(west, north, east), 1_004.0)
        val analyses = mapOf(
            baseline.id to analysis(0, expected = 0.0, additional = 0.0),
            roundabout.id to analysis(0, expected = 0.0, additional = 0.0),
        )
        val selectedWithPreference = CrossTrafficSelector.rank(
            listOf(baseline, roundabout), analyses, CrossTrafficSettings(), listOf(baseline),
            roundaboutsByRoute = mapOf(roundabout.id to 1), preferRoundabouts = true,
        )
        val selectedWithoutPreference = CrossTrafficSelector.rank(
            listOf(baseline, roundabout), analyses, CrossTrafficSettings(), listOf(baseline),
            roundaboutsByRoute = mapOf(roundabout.id to 1), preferRoundabouts = false,
        )

        assertEquals("roundabout", selectedWithPreference.first().id)
        assertEquals("base", selectedWithoutPreference.first().id)
    }

    @Test fun disabledPreferenceMissingDataAndNewTollDoNotForceARoute() {
        val baseline = route("base", listOf(south, centre, east), 1_000.0).copy(crossTraffic = analysis(1, 60.0, 52.5))
        val clean = route("clean", listOf(west, east), 1_010.0).copy(crossTraffic = analysis(0, 0.0, 0.0))
        val map = mapOf(baseline.id to baseline.crossTraffic!!, clean.id to clean.crossTraffic!!)
        assertEquals(listOf(baseline), CrossTrafficSelector.rank(
            listOf(baseline, clean), map, CrossTrafficSettings(enabled = false), standard = listOf(baseline),
        ))
        assertEquals("base", CrossTrafficSelector.rank(
            listOf(baseline, clean), emptyMap(), CrossTrafficSettings(), standard = listOf(baseline),
        ).first().id)
        assertEquals("base", CrossTrafficSelector.rank(
            listOf(baseline, clean.copy(hasToll = true)), map + ("clean" to clean.crossTraffic!!),
            CrossTrafficSettings(), standard = listOf(baseline), RoutingPreferences(),
        ).first().id)
    }

    @Test fun crossTrafficRankingKeepsTheRouteAlreadySelectedForSignalWaitsWhenRiskIsEqual() {
        val faster = route("fast", listOf(south, centre, east), 1_000.0)
        val signalPreferred = route("signal", listOf(west, centre, north), 1_200.0)
        val signals = mapOf(
            faster.id to JunctionAnalysis(
                List(20) { index -> MappedSignal(SignalApproach(index.toLong(), 10, true), (index + 1.0) / 21, 1) },
                0,
            ),
            signalPreferred.id to JunctionAnalysis(emptyList(), 0),
        )
        val signalRanked = JunctionSelector.rank(
            listOf(faster, signalPreferred),
            signals,
            JunctionSettings(),
            standard = listOf(faster),
        )
        assertEquals("signal", signalRanked.first().id)

        val candidates = JunctionSelector.annotateRoutes(listOf(faster, signalPreferred), signals, JunctionSettings())!!
        val noCrossings = mapOf(faster.id to analysis(0, 0.0, 0.0), signalPreferred.id to analysis(0, 0.0, 0.0))
        val finalRoutes = CrossTrafficSelector.rank(
            candidates,
            noCrossings,
            CrossTrafficSettings(),
            standard = signalRanked,
        )

        assertEquals("signal", finalRoutes.first().id)
    }

    @Test fun twoFewerSignalsAndMoreRoundaboutsDoNotJustifyFiveMoreMinutesWithTheSameCrossings() {
        val quicker = route("quicker", listOf(south, centre, east), 1_620.0 - 35 * 13)
        val slower = route("slower", listOf(west, north, east), 1_920.0 - 33 * 13)
        val signals = mapOf(quicker.id to 35, slower.id to 33).mapValues { (_, count) ->
            JunctionAnalysis(List(count) { index -> MappedSignal(null, (index + 1.0) / (count + 1), 1) }, 0)
        }
        val candidates = JunctionSelector.annotateRoutes(listOf(slower, quicker), signals, JunctionSettings())!!
        val noCrossings = candidates.associate { it.id to analysis(0, 0.0, 0.0) }
        val ranked = CrossTrafficSelector.rank(
            routes = candidates,
            analyses = noCrossings,
            settings = CrossTrafficSettings(),
            standard = listOf(candidates[1]),
            roundaboutsByRoute = mapOf(slower.id to 12),
            preferRoundabouts = true,
        )

        assertEquals(listOf(quicker.id, slower.id), ranked.map { it.id })
        assertEquals(1_620.0, ranked.first().estimatedDurationSeconds, 0.0)
        assertEquals(300.0, ranked[1].estimatedDurationSeconds - ranked[0].estimatedDurationSeconds, 0.0)
        assertEquals(30.0, ranked[0].signalDelay!!.expectedSeconds - ranked[1].signalDelay!!.expectedSeconds, 0.0)
    }

    private fun analysis(count: Int, expected: Double, additional: Double) = CrossTrafficRouteAnalysis(
        List(count) { index ->
            CrossTrafficPassage(
                nodeId = index.toLong(),
                manoeuvre = CrossTrafficManoeuvre.RIGHT_FROM_MINOR,
                mainRoadClass = "primary",
                lanes = 2,
                routeFraction = 0.5,
                expectedWaitSeconds = if (count == 0) 0.0 else expected / count,
                additionalSeconds = if (count == 0) 0.0 else additional / count,
                trafficSource = "test",
                confidence = CrossTrafficConfidence.MAPPED_ROAD_TOPOLOGY,
            )
        },
    )

    private fun weekdayMorning() = ZonedDateTime.of(2026, 11, 27, 8, 0, 0, 0, ZoneId.of("Europe/London")).toInstant().toEpochMilli()
    private fun weekdayNight() = ZonedDateTime.of(2026, 11, 27, 23, 0, 0, 0, ZoneId.of("Europe/London")).toInstant().toEpochMilli()
}
