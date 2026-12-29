package app.qalam.pens

import app.qalam.ink.AngleMode
import app.qalam.ink.NibMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeskTest {
    @Test fun everyScriptComesInBothModes() {
        val d = Desk()
        assertEquals(d.builtIn.size, d.builtIn.map { it.id }.toSet().size)
        for (f in Family.entries.filter { it.isScript }) assertEquals(f.title, 2, d.builtIn.count { it.script == f })
    }

    @Test fun samplesAreWholeCurves() {
        for (f in Family.entries) assertEquals(f.title, 2, f.sample.size % 6)
    }

    @Test fun eachPenKeepsItsOwnSettings() {
        val d = Desk().let { it.with(it.pen.copy(widthMm = 9f)) }
        assertEquals(9f, d.pen.widthMm, 0f)
        assertEquals(3f, d.copy(currentId = "Naskh-Classic").pen.widthMm, 0f)
        assertEquals(9f, d.copy(currentId = "Naskh-Classic").copy(currentId = "Thuluth-Classic").pen.widthMm, 0f)
    }

    @Test fun savingAPenRestoresTheOriginal() {
        val d = Desk().let { it.with(it.pen.copy(widthMm = 9f)) }.savingPenAs("Big")
        assertEquals("Big", d.pen.name)
        assertEquals(9f, d.pen.widthMm, 0f)
        assertEquals(5f, d.builtIn[0].widthMm, 0f)
        val gone = d.without(d.pen)
        assertNull(gone.pen.name)
        assertEquals(Family.Thuluth, gone.pen.script)
    }

    @Test fun twistMovesAngleOrTrim() {
        val p = Pen.builtIn(Family.Thuluth, NibMode.Classic)
        assertEquals(65f, p.turned(10f).angle, 0f)
        assertEquals(90f, p.turned(500f).angle, 0f)
        val f = p.copy(angleMode = AngleMode.Follows).turned(-10f)
        assertEquals(55f, f.angle, 0f)
        assertEquals(-10f, f.trim, 0f)
    }
}
