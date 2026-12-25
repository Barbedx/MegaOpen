package ua.megaopen.carview.game

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class GameTest {
    @Test fun raceAndReplay() {
        fun run(): List<Result> {
            val r = Race(Track(55),123)
            val d = Rival(r.player.car,1f,45)
            val cars = r.entries.map { it.car }
            repeat(30) { r.step(.1f,Input(1f)) }
            assertEquals(Phase.RUN,r.phase)
            assertEquals(0f,r.player.car.speed,0f)
            var n = 0
            while (r.phase == Phase.RUN && n++ < 45000) {
                r.step(RaceCar.STEP,d.drive(cars))
            }
            assertEquals(Phase.FINISHED,r.phase)
            assertEquals(3,r.player.lap)
            assertTrue(r.player.bestLap > 0)
            assertTrue(r.entries.all { it.finishedTime != null })
            assertFalse(r.player.estimated)
            assertEquals(listOf(1,2,3,4),r.result().map { it.position })
            assertTrue(r.result().all { it.time >= r.result().first().time })
            return r.result()
        }
        assertEquals(run(),run())
    }

    @Test fun reverseAcrossTheLineDoesNotCount() {
        val r = Race(Track(3),1,1,0)
        repeat(30) { r.step(.1f,Input()) }
        repeat(20) { r.step(.1f,Input(1f)) }
        assertTrue(r.player.s < 10)
        repeat(42) { r.step(.1f,Input(brake=1f)) }
        assertTrue(r.player.wrongWay)
        assertEquals(-25f,r.player.car.speed*3.6f,.2f)
        assertTrue(r.player.s > r.track.length-40)
        r.reset(r.player.car)
        assertFalse(r.player.wrongWay)
        repeat(36) { r.step(.1f,Input(1f)) }
        assertTrue(r.player.s < 40)
        assertEquals(Phase.RUN,r.phase)
    }

    @Test fun performance() {
        val t = Track(8)
        val c = RaceCar(t)
        val gas = Input(1f)
        val stop = Input(brake=1f)
        val speed = 100/3.6f
        repeat(780) { c.step(gas) }
        assertEquals(speed,c.speed,speed*.1f)
        // Put the moving car back on the straight for the long rolling tests.
        fun straight(side: Float) {
            val p = t.at(0f,side)
            c.x = p.x
            c.z = p.z
            c.heading = t.heading(0f)
            c.step(gas)
        }
        c.place(0f,0f)
        repeat(6000) { straight(0f) }
        assertEquals(215f,c.speed*3.6f,21.5f)
        c.place(0f,0f)
        c.speed = speed
        while (c.speed > 0) c.step(stop)
        assertEquals(38f,c.s,3.8f)
        c.place(0f,8f)
        repeat(2400) { straight(8f) }
        assertEquals(60f,c.speed*3.6f,6f)
        c.place(0f,0f)
        c.speed = sqrt(50f*11.28f)
        repeat(70) { c.step(Input(steer=1f)) }
        assertEquals(sqrt(50f*11.28f),50f*c.yawRate,2.37f)
        assertTrue(abs(c.slip) > .5f)
        repeat(120) { c.step(Input()) }
        assertEquals(0f,c.slip,.05f)
        assertEquals(0f,c.yawRate,.01f)
    }

    @Test fun wall() {
        val c = RaceCar(Track(5),0f,10.9f)
        c.heading += .6f
        c.speed = 22f
        repeat(20) { c.step(Input(1f)) }
        assertTrue(c.side <= 11 && c.speed in 10f..21f)
        repeat(120) { c.step(Input(1f,steer=-1f)) }
        assertTrue(c.side < 10 && c.speed > 5)
    }

    @Test fun canPullAwayAfterRidingTheWall() {
        val c = RaceCar(Track(5),0f,11f)
        repeat(480) { c.step(Input(1f,steer=1f)) }
        assertTrue(c.speed > 7 && c.side <= 11)
        repeat(180) { c.step(Input(1f,steer=-1f)) }
        assertTrue(c.side < 8)
    }

    @Test fun countdownAndContact() {
        val r = Race(Track(2),22,1,1)
        r.step(5f,Input(1f))
        assertEquals(2.9f,r.countdown,.001f)
        repeat(29) { r.step(.1f,Input()) }
        r.player.car.place(-9f,-2f)
        r.player.car.speed = 15f
        r.step(RaceCar.STEP,Input())
        val a = r.entries.first().car
        val b = r.player.car
        assertTrue(hypot(a.x-b.x,a.z-b.z) >= 4.29f)
        assertTrue(a.speed > 0 && b.speed < 15)
    }

    @Test fun records() {
        val r = Records()
        r.record(Long.MIN_VALUE,3,61.25f,200f)
        r.record(Long.MIN_VALUE,3,62f,198f)
        r.record(Long.MIN_VALUE,1,80f,80f)
        val copy = Records.fromJson(r.toJson())
        assertEquals(Records.Best(61.25f,198f),copy[Long.MIN_VALUE,3])
        assertEquals(80f,copy[Long.MIN_VALUE,1]!!.total,0f)
        assertNull(copy[0,3])
    }

    @Test fun mesh() {
        val t = Track(17)
        for (mesh in listOf(TrackMesh.kerbs(t),TrackMesh.line(t))) {
            assertTrue(mesh.chunks.isNotEmpty())
            for (chunk in mesh.chunks) {
                val v = chunk.vertices
                assertTrue(v.size <= 600000 && v.all { it.isFinite() })
                for (i in v.indices step 10) {
                    assertEquals(1f,v[i+4],0f)
                    assertEquals(0f,hypot(v[i+3],v[i+5]),0f)
                }
                assertTrue(chunk.indices.all { it in 0 until v.size/10 })
                for (i in chunk.indices.indices step 3) {
                    val a = chunk.indices[i]*10
                    val b = chunk.indices[i+1]*10
                    val c = chunk.indices[i+2]*10
                    assertTrue((v[b+2]-v[a+2])*(v[c]-v[a]) > (v[b]-v[a])*(v[c+2]-v[a+2]))
                }
            }
        }
    }

    @Test fun driversStayOnAndFinish() {
        for (seed in 0L..9L) {
            val t = Track(seed)
            var last = Int.MAX_VALUE
            for (skill in listOf(0f,.5f,1f)) {
                val c = RaceCar(t)
                val d = Rival(c,skill,seed)
                var distance = 0.0
                var ticks = 0
                while (distance < 3*t.length && ticks < 45000) {
                    val old = c.s
                    c.step(d.drive())
                    distance += t.delta(c.s-old)
                    ticks++
                    assertTrue(c.speed > 0)
                    assertTrue(abs(c.side) <= t.width/2+1.5f)
                }
                assertTrue("$seed $skill $ticks", ticks < 45000 && ticks < last)
                last = ticks
            }
        }
    }

    @Test fun circuitsAndCoordinates() {
        for (seed in 0L..29L) {
            val t = Track(seed)
            assertTrue(t.length in 1100f..1800f)
            assertEquals(t.at(0f),t.at(t.length))
            val n = t.points.x.size
            var corners = 0
            for (i in 0 until n) {
                val s = i*t.spacing
                val p = t.at(s)
                val q = t.at(s+t.spacing)
                assertEquals(4f,hypot(q.x-p.x,q.z-p.z),.03f)
                assertTrue(abs(t.curvature(s)) <= 1f/22)
                if (abs(t.curvature(s)) > 1f/70 && abs(t.curvature(s-t.spacing)) <= 1f/70) corners++
                for (j in i+10..min(n-1,i+n-10)) {
                    assertTrue(hypot(t.points.x[j]-p.x,t.points.z[j]-p.z) > 34)
                }
                for (side in listOf(-10f,0f,6f)) {
                    val a = t.at(s+1.3f,side)
                    val b = t.nearest(a.x,a.z)
                    assertEquals(s+1.3f,b.s,.005f)
                    assertEquals(side,b.side,.005f)
                }
            }
            assertTrue(corners >= 5)
            for (i in -60..90) assertEquals(t.heading(0f),t.heading(i.toFloat()),.002f)
        }
    }

    @Test fun theTownKeepsOffTheTrack() {
        for (seed in 1L..12L) {
            val t = Track(seed); val w = RaceWorld.tile(t); val m = RaceWorld.MIDDLE
            assertTrue(w.buildings.size > 100)
            for (b in w.buildings) for (i in b.outline.indices step 2) assertTrue(abs(t.nearest(b.outline[i]-m,b.outline[i+1]-m).side) > 13)
            for (l in w.dress!!.things.lamps) assertTrue(abs(t.nearest(l.x-m,l.z-m).side) > 11.5f)
            for (x in w.dress!!.things.trees) assertTrue(abs(t.nearest(x.x-m,x.z-m).side) > 12)
        }
    }

    @Test fun theDriveHoldsTheRaceUntilItStarts() {
        val r = Race(Track(1),1); val d = RaceDrive(r,ua.megaopen.carview.world.Place.of(RaceWorld.tile(r.track)))
        d.night = true
        d.gas = 1f
        repeat(100) { d.step(.05f) }
        assertEquals(Phase.COUNTDOWN,r.phase)
        d.paused = false
        val s = List(100) { d.step(.05f) }.last()
        assertEquals(Phase.RUN,r.phase)
        assertTrue(s.speedKmh > 20 && s.lamps.dipped && !s.lamps.brake)
        assertEquals(3,d.others.size)
        assertEquals(90f,RaceWorld.north(0f),.001f)
    }
}
