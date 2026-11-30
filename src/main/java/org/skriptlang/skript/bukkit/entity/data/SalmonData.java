package org.skriptlang.skript.bukkit.entity.data;

import ch.njol.skript.lang.Literal;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.variables.Variables;
import ch.njol.util.coll.CollectionUtils;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Salmon;
import org.bukkit.entity.Salmon.Variant;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.bukkit.entity.EntityData;

import java.util.Objects;

public class SalmonData extends EntityData<Salmon> {

	private static Variant[] VARIANTS;

	private static EntityDataPatterns<Variant> GROUPS;

	public static void register() {
		VARIANTS = Salmon.Variant.values();
		GROUPS = new EntityDataPatterns<>(
			new PatternGroup<>(0, "salmon:s @a", "[any] salmon[plural:s]"),
			new PatternGroup<>(1, "small salmon:s @a", Variant.SMALL, "small salmon[plural:s]"),
			new PatternGroup<>(2, "medium salmon:s @a", Variant.MEDIUM, "medium salmon[plural:s]"),
			new PatternGroup<>(3, "large salmon:s @a", Variant.LARGE, "large salmon[plural:s]")
		);

		Variables.yggdrasil.registerSingleClass(Variant.class, "Salmon.Variant");

		registerInfo(
			infoBuilder(SalmonData.class, "salmon")
				.dataPatterns(GROUPS)
				.entityType(EntityType.SALMON)
				.entityClass(Salmon.class)
				.supplier(SalmonData::new)
				.build()
		);
	}

	private @Nullable Variant variant = null;

	public SalmonData() {}

	/**
	 * @deprecated Use {@link #SalmonData(Variant)}
	 */
	@Deprecated(since = "INSERT VERSION", forRemoval = true)
	public SalmonData(@Nullable Object variant) {
		this((Variant) variant);
	}

	public SalmonData(@Nullable Variant variant) {
		this.variant = variant;
		super.groupIndex = GROUPS.getIndex(this.variant);
	}

	@Override
	protected boolean init(Literal<?>[] exprs, int matchedGroup, int matchedPattern, ParseResult parseResult) {
		variant = GROUPS.getData(matchedGroup);
		return true;
	}

	@Override
	protected boolean init(@Nullable Class<? extends Salmon> entityClass, @Nullable Salmon salmon) {
		if (salmon != null) {
			variant = salmon.getVariant();
			super.groupIndex = GROUPS.getIndex(variant);
		}
		return true;
	}

	@Override
	public void set(Salmon entity) {
		Variant variant = this.variant;
		if (variant == null)
			variant = CollectionUtils.getRandom(VARIANTS);
		assert variant != null;
		entity.setVariant(variant);
	}

	@Override
	protected boolean match(Salmon entity) {
		return variant == null || variant == entity.getVariant();
	}

	@Override
	public Class<? extends Salmon> getType() {
		return Salmon.class;
	}

	@Override
	public @NotNull EntityData<?> getSuperType() {
		return new SalmonData();
	}

	@Override
	protected int hashCode_i() {
		return Objects.hashCode(variant);
	}

	@Override
	protected boolean equals_i(EntityData<?> entityData) {
		if (!(entityData instanceof SalmonData other))
			return false;
        return variant == other.variant;
    }

	@Override
	public boolean isSupertypeOf(EntityData<?> entityData) {
		if (!(entityData instanceof SalmonData other))
			return false;
		return dataMatch(variant, other.variant);
	}

}
