package org.skriptlang.skript.bukkit.itemcomponents.equippable.elements.expressions;

import ch.njol.skript.bukkitutil.SoundUtils;
import ch.njol.skript.classes.Changer.ChangeMode;
import ch.njol.skript.doc.*;
import ch.njol.skript.expressions.base.SimplePropertyExpression;
import ch.njol.util.coll.CollectionUtils;
import net.kyori.adventure.key.Key;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.bukkit.itemcomponents.equippable.EquippableExperimentSyntax;
import org.skriptlang.skript.bukkit.itemcomponents.equippable.EquippableWrapper;
import org.skriptlang.skript.registration.SyntaxRegistry;

@Name("Equippable Component - Shear Sound")
@Description("""
	The sound to be played when the item is sheared off of an entity.
	NOTE: Equippable component elements are experimental. Thus, they are subject to change and may not work as intended.
	""")
@Example("set the shear sound of {_item} to \"entity.experience_orb.pickup\"")
@Example("""
	set {_component} to the equippable component of {_item}
	set the shear sound of {_component} to "block.note_block.pling"
	""")
@RequiredPlugins("Minecraft 1.21.6+")
@Since("2.13")
public class ExprEquipCompShearSound extends SimplePropertyExpression<EquippableWrapper, String> implements EquippableExperimentSyntax {

	public static void register(SyntaxRegistry registry) {
		if (!EquippableWrapper.HAS_SHEAR_SOUND)
			return;
		registry.register(SyntaxRegistry.EXPRESSION,
			infoBuilder(ExprEquipCompShearSound.class, String.class, "shear[ed [off]] sound", "equippablecomponents", true)
				.supplier(ExprEquipCompShearSound::new)
				.build()
		);
	}

	@Override
	public @Nullable String convert(EquippableWrapper wrapper) {
		Object shearSound = EquippableWrapper.getShearSound(wrapper.getComponent());
		Key key;
		if (shearSound instanceof Sound sound) {
			key = Registry.SOUND_EVENT.getKey(sound);
		} else {
			key = (Key) shearSound;
		}
		return key == null ? null : key.toString();
	}

	@Override
	public Class<?> @Nullable [] acceptChange(ChangeMode mode) {
		if (mode == ChangeMode.SET || mode == ChangeMode.DELETE)
			return CollectionUtils.array(String.class);
		return null;
	}

	@Override
	public void change(Event event, Object @Nullable [] delta, ChangeMode mode) {
		Sound enumSound;
		if (delta != null) {
			String soundString = (String) delta[0];
			enumSound = SoundUtils.getSound(soundString);
			if (enumSound == null) {
				error("Could not find a sound with the id '" + soundString + "'.");
				return;
			}
		} else {
			enumSound = null;
		}
		for (EquippableWrapper wrapper : getExpr().getArray(event)) {
			wrapper.editBuilder(builder -> EquippableWrapper.setShearSound(builder, enumSound));
		}
	}

	@Override
	public Class<String> getReturnType() {
		return String.class;
	}

	@Override
	protected String getPropertyName() {
		return "shear sound";
	}

}
