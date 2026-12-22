package org.skriptlang.skript.bukkit.itemcomponents.equippable;

import ch.njol.skript.Skript;
import ch.njol.skript.util.ItemSource;
import io.papermc.paper.datacomponent.DataComponentType.Valued;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Equippable;
import io.papermc.paper.datacomponent.item.Equippable.Builder;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.set.RegistryKeySet;
import net.kyori.adventure.key.Key;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.bukkit.itemcomponents.ComponentUtils;
import org.skriptlang.skript.bukkit.itemcomponents.ComponentWrapper;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collection;
import java.util.function.Consumer;

/**
 * A {@link ComponentWrapper} for getting and setting data on an {@link Equippable} component.
 */
@SuppressWarnings("UnstableApiUsage")
public class EquippableWrapper extends ComponentWrapper<Equippable, Builder> {

	public static final boolean HAS_EQUIP_ON_INTERACT = Skript.methodExists(Equippable.class, "equipOnInteract");
	public static final boolean HAS_CAN_BE_SHEARED = Skript.methodExists(Equippable.class, "canBeSheared");
	public static final boolean HAS_SHEAR_SOUND = Skript.methodExists(Equippable.class, "shearSound");

	// null on 26.4+
	private static final @Nullable MethodHandle LEGACY_GET_EQUIP_SOUND;
	private static final @Nullable MethodHandle LEGACY_SET_EQUIP_SOUND;
	private static final @Nullable MethodHandle LEGACY_GET_SHEAR_SOUND;
	private static final @Nullable MethodHandle LEGACY_SET_SHEAR_SOUND;

	static {
		MethodHandle legacyGetEquipSound = null;
		MethodHandle legacySetEquipSound = null;
		MethodHandle legacyGetShearSound = null;
		MethodHandle legacySetShearSound = null;
		if (Skript.methodExists(Equippable.Builder.class, "equipSound", Key.class)) {
			try {
				MethodHandles.Lookup lookup = MethodHandles.lookup();
				//noinspection JavaLangInvokeHandleSignature
				legacyGetEquipSound = lookup.findVirtual(Equippable.class, "equipSound",
					MethodType.methodType(Key.class));
				//noinspection JavaLangInvokeHandleSignature
				legacySetEquipSound = lookup.findVirtual(Equippable.Builder.class, "equipSound",
					MethodType.methodType(Equippable.Builder.class, Key.class));
				//noinspection JavaLangInvokeHandleSignature
				legacyGetShearSound = lookup.findVirtual(Equippable.class, "shearSound",
					MethodType.methodType(Key.class));
				//noinspection JavaLangInvokeHandleSignature
				legacySetShearSound = lookup.findVirtual(Equippable.Builder.class, "shearSound",
					MethodType.methodType(Equippable.Builder.class, Key.class));
			} catch (NoSuchMethodException | IllegalAccessException e) {
				Skript.exception(e, "Failed to load legacy equippable component sounds support.");
			}
		}
		LEGACY_GET_EQUIP_SOUND = legacyGetEquipSound;
		LEGACY_SET_EQUIP_SOUND = legacySetEquipSound;
		LEGACY_GET_SHEAR_SOUND = legacyGetShearSound;
		LEGACY_SET_SHEAR_SOUND = legacySetShearSound;
	}

	public EquippableWrapper(ItemStack itemStack) {
		super(itemStack);
	}

	public EquippableWrapper(ItemSource<?> itemSource) {
		super(itemSource);
	}

	public EquippableWrapper(Equippable component) {
		super(component);
	}

	public EquippableWrapper(Builder builder) {
		super(builder);
	}

	@Override
	public Valued<Equippable> getDataComponentType() {
		return DataComponentTypes.EQUIPPABLE;
	}

	@Override
	protected Equippable getComponent(ItemStack itemStack) {
		Equippable equippable = itemStack.getData(DataComponentTypes.EQUIPPABLE);
		if (equippable != null)
			return equippable;
		return Equippable.equippable(EquipmentSlot.HEAD).build();
	}

	@Override
	protected Builder getBuilder(ItemStack itemStack) {
		Equippable equippable = itemStack.getData(DataComponentTypes.EQUIPPABLE);
		if (equippable != null)
			return equippable.toBuilder();
		return Equippable.equippable(EquipmentSlot.HEAD);
	}

	@Override
	protected void setComponent(ItemStack itemStack, Equippable component) {
		itemStack.setData(DataComponentTypes.EQUIPPABLE, component);
	}

	@Override
	protected Builder getBuilder(Equippable component) {
		return component.toBuilder();
	}

	@Override
	public EquippableWrapper clone() {
		EquippableWrapper clone = newWrapper();
		Equippable base = getComponent();
		clone.applyComponent(clone(base.slot()));
		return clone;
	}

	/**
	 * Returns a cloned {@link Equippable} of this {@link EquippableWrapper} with a new {@link EquipmentSlot}.
	 */
	public Equippable clone(EquipmentSlot slot) {
		Equippable base = getComponent();
		Builder builder = Equippable.equippable(slot)
			.allowedEntities(base.allowedEntities())
			.cameraOverlay(base.cameraOverlay())
			.damageOnHurt(base.damageOnHurt())
			.dispensable(base.dispensable())
			.swappable(base.swappable())
			.assetId(base.assetId());
		setEquipSound(builder, getEquipSound(base));
		if (HAS_EQUIP_ON_INTERACT) {
			builder.equipOnInteract(base.equipOnInteract());
		}
		if (HAS_CAN_BE_SHEARED) {
			builder.canBeSheared(base.canBeSheared());
		}
		if (HAS_SHEAR_SOUND) {
			setShearSound(builder, getShearSound(base));
		}
		return builder.build();
	}

	@Override
	public Equippable newComponent() {
		return newBuilder().build();
	}

	@Override
	public Builder newBuilder() {
		return Equippable.equippable(EquipmentSlot.HEAD);
	}

	@Override
	public EquippableWrapper newWrapper() {
		return newInstance();
	}

	/**
	 * Returns a {@link Collection} of {@link EntityType}s that are allowed to wear with this {@link EquippableWrapper}.
	 */
	public Collection<EntityType> getAllowedEntities() {
		return getAllowedEntities(getComponent());
	}

	/**
	 * Updates the model/assetId of this {@link EquippableWrapper} with {@code key}.
	 * @param key The {@link Key} to set to.
	 * @deprecated Use {@link Equippable.Builder#assetId(Key)} with {@link #editBuilder(Consumer)}.
	 */
	@Deprecated(forRemoval = true, since = "INSERT VERSION")
	public void setAssetId(Key key) {
		editBuilder(builder -> builder.assetId(key));
	}

	/**
	 * Returns the model/assetId {@link Key} of this {@link EquippableWrapper}.
	 * @deprecated Use {@link Equippable#assetId()} with {@link #getComponent()}.
	 */
	@Deprecated(forRemoval = true, since = "INSERT VERSION")
	public Key getAssetId() {
		return getComponent().assetId();
	}

	/**
	 * Get an {@link EquippableWrapper} with a new {@link Equippable} component.
	 */
	public static EquippableWrapper newInstance() {
		return new EquippableWrapper(
			Equippable.equippable(EquipmentSlot.HEAD)
		);
	}

	@ApiStatus.Internal
	public static @Nullable Object getEquipSound(Equippable equippable) {
		if (LEGACY_GET_EQUIP_SOUND == null) {
			return equippable.equipSound();
		}
		try {
			return (Key) LEGACY_GET_EQUIP_SOUND.invoke(equippable);
		} catch (Throwable e) {
			Skript.exception("Failed to obtain legacy equippable component equip sound");
			return null;
		}
	}

	@ApiStatus.Internal
	public static void setEquipSound(Equippable.Builder builder, @Nullable Object equipSound) {
		if (LEGACY_SET_EQUIP_SOUND == null) {
			builder.equipSound((Sound) equipSound);
		} else {
			if (equipSound instanceof Sound sound) {
				equipSound = Registry.SOUND_EVENT.getKey(sound);
			}
			try {
				LEGACY_SET_EQUIP_SOUND.invoke(builder, equipSound);
			} catch (Throwable e) {
				Skript.exception("Failed to set equippable component's equip sound.");
			}
		}
	}

	@ApiStatus.Internal
	public static @Nullable Object getShearSound(Equippable equippable) {
		if (LEGACY_GET_SHEAR_SOUND == null) {
			return equippable.shearSound();
		}
		try {
			return (Key) LEGACY_GET_SHEAR_SOUND.invoke(equippable);
		} catch (Throwable e) {
			Skript.exception("Failed to obtain legacy equippable component shear sound");
			return null;
		}
	}

	@ApiStatus.Internal
	public static void setShearSound(Equippable.Builder builder, @Nullable Object shearSound) {
		if (LEGACY_SET_SHEAR_SOUND == null) {
			builder.shearSound((Sound) shearSound);
		} else {
			if (shearSound instanceof Sound sound) {
				shearSound = Registry.SOUND_EVENT.getKey(sound);
			}
			try {
				LEGACY_SET_SHEAR_SOUND.invoke(builder, shearSound);
			} catch (Throwable e) {
				Skript.exception("Failed to set equippable component's shear sound.");
			}
		}
	}

	/**
	 * Returns the model/assetId {@link Key} of {@code component}.
	 * <p>
	 *     Paper 1.21.2 to 1.21.3 uses #model
	 *     Paper 1.21.4+ uses #assetId
	 * </p>
	 * @param component The {@link Equippable} component to retrieve.
	 * @return The {@link Key}.
	 * @deprecated Skript no longer supports versions older than 1.21.4. Use {@link Equippable#assetId()}.
	 */
	@Deprecated(forRemoval = true, since = "INSERT VERSION")
	public static Key getAssetId(Equippable component) {
		return component.assetId();
	}

	/**
	 * Updates the model/assetId of {@code builder} with {@code key}.
	 * <p>
	 *     Paper 1.21.2 to 1.21.3 uses #model
	 *     Paper 1.21.4+ uses #assetId
	 * </p>
	 * @param builder The {@link Builder} to update.
	 * @param key The {@link Key} to set to.
	 * @return {@code builder}.
	 * @deprecated Skript no longer supports versions older than 1.21.4. Use {@link Builder#assetId(Key)}.
	 */
	@Deprecated(forRemoval = true, since = "INSERT VERSION")
	public static Builder setAssetId(Builder builder, Key key) {
		return builder.assetId(key);
	}

	/**
	 * Returns a {@link Collection} of {@link EntityType}s that are allowed to wear with this {@code component}.
	 * <p>
	 *     Paper originally returns {@link RegistryKeySet} but has no real modification capabilities.
	 * </p>
	 * @param component The {@link Equippable} component to get from.
	 * @return The allowed {@link EntityType}s.
	 */
	public static Collection<EntityType> getAllowedEntities(Equippable component) {
		return ComponentUtils.registryKeySetToCollection(component.allowedEntities(), Registry.ENTITY_TYPE);
	}

	/**
	 * Converts {@code entityTypes} into a {@link RegistryKeySet} to update the allowed entities of an {@link Equippable} component.
	 * @param entityTypes The allowed {@link EntityType}s.
	 * @return {@link RegistryKeySet} representation of {@code entityTypes}.
	 */
	public static RegistryKeySet<EntityType> convertAllowedEntities(Collection<EntityType> entityTypes) {
		return ComponentUtils.collectionToRegistryKeySet(entityTypes, RegistryKey.ENTITY_TYPE);
	}

}
