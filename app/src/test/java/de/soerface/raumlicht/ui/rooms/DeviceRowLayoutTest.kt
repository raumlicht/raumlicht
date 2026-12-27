package de.soerface.raumlicht.ui.rooms

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceRowLayoutTest {
    @Test fun besideWhenEverythingFits() = assertFalse(DeviceRowLayout.actionsBelow(width = 900, infoWidth = 500, actionsWidth = 400))
    @Test fun belowWhenTheTextWouldBeCut() = assertTrue(DeviceRowLayout.actionsBelow(width = 900, infoWidth = 501, actionsWidth = 400))
    @Test fun belowWhenTheTextIsWiderThanTheRow() = assertTrue(DeviceRowLayout.actionsBelow(width = 900, infoWidth = 1200, actionsWidth = 100))
    @Test fun neverBelowWithoutActions() = assertFalse(DeviceRowLayout.actionsBelow(width = 900, infoWidth = 1200, actionsWidth = 0))
}
