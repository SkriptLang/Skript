package org.skriptlang.skript.bukkit.types;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.junit.Test;

import java.io.NotSerializableException;
import java.io.StreamCorruptedException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class ItemStackClassInfoTest {

	@Test
	public void testSerialization() throws NotSerializableException, StreamCorruptedException {
		var serializer = new ItemStackClassInfo().getSerializer();
		assertNotNull(serializer);

		// regular item
		ItemStack regular = ItemStack.of(Material.STONE, 32);
		regular.addUnsafeEnchantment(Enchantment.MENDING, 1);
		assertEquals(regular, serializer.deserialize(ItemStack.class, serializer.serialize(regular)));

		// edge cases
		assertEquals(ItemStack.empty(), serializer.deserialize(ItemStack.class, serializer.serialize(ItemStack.empty())));
		ItemStack large = ItemStack.of(Material.APPLE, 100);
		assertEquals(large, serializer.deserialize(ItemStack.class, serializer.serialize(large)));
	}

}
