package ch.njol.skript.effects;

import ch.njol.skript.Skript;
import ch.njol.skript.aliases.ItemData;
import ch.njol.skript.aliases.ItemType;
import ch.njol.skript.bukkitutil.PlayerUtils;
import ch.njol.skript.doc.Description;
import ch.njol.skript.doc.Example;
import ch.njol.skript.doc.Name;
import ch.njol.skript.doc.Since;
import ch.njol.skript.lang.Effect;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.util.Kleenean;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Equippable;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.set.RegistryKeySet;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.EntityType;
import org.bukkit.event.Event;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.UnknownNullability;

import java.util.ArrayList;

@Name("Equip")
@Description({
	"Equips or unequips an entity with the given itemtypes (usually armor).",
	"This effect will replace any armor that the entity is already wearing."
})
@Example("equip player with diamond helmet")
@Example("equip player with diamond leggings, diamond chestplate, and diamond boots")
@Example("unequip diamond chestplate from player")
@Example("unequip player's armor")
@Since({"1.0", "2.7 (multiple entities, unequip)"})
public class EffEquip extends Effect {

	private static final ArrayList<EquipmentSlot> WEARABLE_EQUIPMENT_SLOTS;
	static {
		WEARABLE_EQUIPMENT_SLOTS = new ArrayList<>();
		for (EquipmentSlot slot : EquipmentSlot.values()) {
			if (!slot.isHand()) {
				WEARABLE_EQUIPMENT_SLOTS.add(slot);
			}
		}
	}

	static {
		Skript.registerEffect(EffEquip.class,
				"equip [%livingentities%] with %itemtypes%",
				"make %livingentities% wear %itemtypes%",
				"unequip %itemtypes% [from %livingentities%]",
				"unequip %livingentities%'[s] (armo[u]r|equipment)");
	}

	private Expression<LivingEntity> entities;
	private @UnknownNullability Expression<ItemType> itemTypes;

	private boolean isEquip = true;

	@Override
	@SuppressWarnings("unchecked")
	public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, ParseResult parser) {
		if (matchedPattern == 0 || matchedPattern == 1) {
			entities = (Expression<LivingEntity>) exprs[0];
			itemTypes = (Expression<ItemType>) exprs[1];
		} else if (matchedPattern == 2) {
			itemTypes = (Expression<ItemType>) exprs[0];
			entities = (Expression<LivingEntity>) exprs[1];
			isEquip = false;
		} else if (matchedPattern == 3) {
			entities = (Expression<LivingEntity>) exprs[0];
			isEquip = false;
		}
		return true;
	}

	@Override
	protected void execute(Event event) {
		LivingEntity[] entities = this.entities.getArray(event);
		if (this.itemTypes == null) {
			for (LivingEntity entity : entities) {
				if (entity.getEquipment() instanceof EntityEquipment equipment) {
					for (EquipmentSlot wearableSlot : WEARABLE_EQUIPMENT_SLOTS) {
						equipment.setItem(wearableSlot, null);
					}
				}
			}
			return;
		}

		for (ItemType type : this.itemTypes.getArray(event)) {
			for (ItemStack item : type.getAll()) {

				EquipmentSlot slot;
				Equippable equippableData = item.getData(DataComponentTypes.EQUIPPABLE);

				if (equippableData != null && !equippableData.slot().isHand()) {
					slot = equippableData.slot();
				} else {
					slot = EquipmentSlot.HEAD;
				}

				for (LivingEntity entity : entities) {
					if (!(entity.getEquipment() instanceof EntityEquipment equipment))
						continue;

					if (isEquip) {
						if (equippableData != null && equippableData.allowedEntities() instanceof RegistryKeySet<EntityType> allowedEntities) {
							TypedKey<EntityType> entityTypeKey = RegistryKey.ENTITY_TYPE.typedKey(entity.getType().key());
							if (!allowedEntities.contains(entityTypeKey))
								slot = EquipmentSlot.HEAD;
						}
						equipment.setItem(slot, item);

					} else {
						for (EquipmentSlot wearableSlot : WEARABLE_EQUIPMENT_SLOTS) { // Redundancy for detecting & unequipping all instances of the item
							ItemType equipped = new ItemType(equipment.getItem(wearableSlot));
							if (equipped.isSimilar(type)) {
								equipment.setItem(wearableSlot, null);
							}
						}
					}
					if (entity instanceof Player player)
						PlayerUtils.updateInventory(player);
				}
			}
		}
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		if (isEquip) {
			assert itemTypes != null;
			return "equip " + entities.toString(event, debug) + " with " + itemTypes.toString(event, debug);
		} else if (itemTypes != null) {
			return "unequip " + itemTypes.toString(event, debug) + " from " + entities.toString(event, debug);
		} else {
			return "unequip " + entities.toString(event, debug) + "'s equipment";
		}
	}
}