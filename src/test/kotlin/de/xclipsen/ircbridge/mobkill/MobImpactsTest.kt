package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MobImpactsTest {
	private val impacts = MobImpacts()

	@Suppress("DEPRECATION")
	@BeforeTest
	fun boot() {
		BlockWorld.boot()
		Items.IRON_SWORD.builtInRegistryHolder().let { if (!it.areComponentsBound()) it.bindComponents(DataComponentMap.EMPTY) }
		AotvMana.reset()
	}

	@AfterTest
	fun reset() = AotvMana.reset()

	private fun sword(vararg lore: String) = ItemStack(Items.IRON_SWORD).also { stack -> stack.set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it) })) }

	private val hyperion by lazy {
		sword("Damage: +339", "Ability: Shadow Fury", "Mana Cost: 50", "Ability: Wither Impact  RIGHT CLICK", "Teleport 10 blocks ahead of you", "Mana Cost: 108")
	}

	private fun mana(now: Int) = AotvMana.onActionBar(Component.literal("20/20❤     $now/1,000✎ Mana"))

	private fun cast(x: Double, z: Double) = ImpactAim.Cast(0.0f, 30.0f, x, 100.0, z, listOf(7, 8))

	private fun fire(tick: Long, z: Double = 8.5, ms: Long = System.currentTimeMillis()) = impacts.fired(cast(0.5, z), 108, 0.5, 100.0, 0.5, tick, tick, ms)

	private fun flying(z: Double, tick: Long, window: Long = 30): Boolean {
		impacts.track(0.5, 100.0, z, tick, window)
		return impacts.flight != null
	}

	@Test
	fun `only a blade with the ability has a cost, the one below its name`() {
		assertEquals(108, impacts.cost(0, hyperion))
		assertEquals(108, impacts.cost(0, hyperion))
		assertEquals(108, impacts.cost(1, sword("§6Ability: Wither Impact  §e§lRIGHT CLICK", "§8Mana Cost: §3108")), "with color codes in the text")
		assertNull(impacts.cost(1, sword("Ability: Implosion", "Mana Cost: 300")))
		assertNull(impacts.cost(1, ItemStack(Items.IRON_SWORD)))
		assertNull(impacts.cost(0, sword("Damage: +100")), "another item in the slot")
	}

	@Test
	fun `a click the action bar does not show yet is paid for as well`() {
		mana(250)
		assertTrue(impacts.affords(108, 0, 0))
		assertTrue(impacts.affords(108, 100, 0))
		assertFalse(impacts.affords(108, 150, 0), "the mana of the heal item")
		val later = System.currentTimeMillis() + 1_000
		fire(1, ms = later)
		assertTrue(impacts.affords(108, 0, 2))
		fire(9, ms = later)
		assertFalse(impacts.affords(108, 0, 10))
	}

	@Test
	fun `without mana it waits and takes its hits back`() {
		mana(1_000)
		fire(10)
		assertEquals(listOf(7, 8), impacts.onNoMana(14, lastClick = 10))
		assertEquals(0, impacts.count)
		assertFalse(impacts.affords(108, 0, 20))
		assertTrue(impacts.affords(108, 0, 60))
		assertEquals(emptyList(), impacts.onNoMana(61, lastClick = 10), "of something else")
	}

	@Test
	fun `a refusal costs one click, and only ours`() {
		fire(10)
		fire(15)
		assertEquals(emptyList(), impacts.onNoMana(18, lastClick = 17), "the heal item was clicked after it")
		assertEquals(listOf(7, 8), impacts.onNoMana(18, lastClick = 15))
		assertEquals(emptyList(), impacts.onNoMana(19, lastClick = 10), "the same refusal again")
		assertEquals(1, impacts.count)
	}

	@Test
	fun `it flies until the feet have jumped`() {
		assertFalse(flying(0.5, 9))
		fire(10)
		assertTrue(flying(0.5, 10))
		assertTrue(flying(0.7, 12))
		assertFalse(flying(8.5, 13))
	}

	@Test
	fun `one that stays ends after a moment, one that never comes after a second`() {
		flying(0.5, 9)
		fire(10, z = 0.5)
		assertTrue(flying(0.5, 12))
		assertFalse(flying(0.5, 15))
		fire(20)
		assertTrue(flying(0.5, 40))
		assertFalse(flying(0.5, 46))
		fire(50)
		assertTrue(flying(0.5, 56, window = 6))
		assertFalse(flying(0.5, 57, window = 6), "no longer than the server takes to answer")
	}

	@Test
	fun `feet that run on are not waited for after a click that stays, but its late teleport is known`() {
		flying(0.5, 9)
		fire(10, z = 1.5)
		assertTrue(flying(2.0, 12))
		assertFalse(flying(3.5, 15))
		assertTrue(impacts.explains(0.5, 100.0, 1.5, 17))
		assertFalse(flying(1.5, 17), "back where it led")
		assertFalse(impacts.explains(0.5, 100.0, 1.5, 21))
	}

	@Test
	fun `feet that run to where it leads are no teleport, and that one is still known later`() {
		flying(0.5, 9)
		fire(10)
		for (tick in 11..14) assertTrue(flying(0.5 + (tick - 10) * 1.6, tick.toLong()), "tick $tick")
		assertFalse(flying(8.0, 15))
		flying(9.0, 16)
		assertTrue(impacts.explains(0.5, 100.0, 8.5, 25))
	}

	@Test
	fun `only a jump within its range and time is its own`() {
		assertFalse(impacts.explains(0.5, 100.0, 8.5, 10))
		fire(10)
		assertTrue(impacts.explains(0.5, 100.0, 8.5, 14))
		assertTrue(impacts.explains(0.5, 100.0, 12.5, 14), "it may land otherwise than expected")
		assertFalse(impacts.explains(0.5, 100.0, 30.5, 14))
		assertFalse(impacts.explains(0.5, 100.0, 8.5, 60))
	}

	@Test
	fun `one click explains one teleport`() {
		flying(0.5, 9)
		fire(10)
		assertFalse(flying(8.5, 14))
		assertTrue(impacts.explains(0.5, 100.0, 8.5, 14))
		assertTrue(impacts.explains(0.5, 100.0, 8.5, 16), "the turn that comes with it")
		assertFalse(impacts.explains(0.5, 100.0, 3.5, 20), "somebody else's")
	}

	@Test
	fun `a late teleport is known after the next click`() {
		flying(0.5, 9)
		fire(10)
		assertFalse(flying(0.5, 20, window = 8))
		fire(21, z = 4.5)
		assertTrue(flying(8.5, 22), "the first one's")
		assertTrue(impacts.explains(0.5, 100.0, 8.5, 22))
		assertFalse(flying(4.5, 27))
	}

	@Test
	fun `whatever stands around the landing may be hurt by it`() {
		flying(0.5, 9)
		fire(10)
		assertTrue(impacts.covers(0.5, 100.0, 14.5, 12))
		flying(6.5, 13)
		assertFalse(impacts.covers(0.5, 100.0, 14.5, 14), "it landed elsewhere")
		assertTrue(impacts.covers(0.5, 100.0, 12.5, 14))
		assertFalse(impacts.covers(0.5, 100.0, 12.5, 40))
	}
}
