package de.soerface.raumlicht.ui

import de.soerface.raumlicht.data.SavedPaint
import de.soerface.raumlicht.map.PaintTool
import org.junit.Assert.assertEquals
import org.junit.Test

class SavedToolsTest {
    @Test
    fun whatWasSavedForBothViewsStartsBothAreas() {
        val old = SavedPaint(colors = emptyList(), tool = PaintTool.LIGHT.name, brushSize = 3f, lightSize = 2f)
        assertEquals(AreaTools(PaintTool.LIGHT, brushSize = 3f, lightSize = 2f), SavedTools.flat(old))
        assertEquals(SavedTools.flat(old), SavedTools.space(old))
    }

    @Test
    fun theAreasKeepTheirOwnTools() {
        val s = SavedPaint(colors = emptyList(), tool = PaintTool.BRUSH.name, brushSize = 3f, lightSize = 2f, tool3D = PaintTool.LIGHT.name, brushSize3D = 1f)
        assertEquals(AreaTools(PaintTool.BRUSH, brushSize = 3f, lightSize = 2f), SavedTools.flat(s))
        // the size not set in 3D yet is the common one
        assertEquals(AreaTools(PaintTool.LIGHT, brushSize = 1f, lightSize = 2f), SavedTools.space(s))
    }
}
