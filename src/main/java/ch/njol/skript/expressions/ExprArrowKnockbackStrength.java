package ch.njol.skript.expressions;

import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;

import ch.njol.skript.Skript;
import ch.njol.skript.classes.Changer.ChangeMode;
import ch.njol.skript.doc.Description;
import ch.njol.skript.doc.Example;
import ch.njol.skript.doc.Name;
import ch.njol.skript.doc.Since;
import ch.njol.skript.expressions.base.SimplePropertyExpression;
import ch.njol.util.coll.CollectionUtils;

@Name("Arrow Knockback Strength")
@Description("An arrow's knockback strength.")
@Example("""
	on shoot:
		event-projectile is an arrow
		set arrow knockback strength of event-projectile to 10
	""")
@Since("2.5.1")
public class ExprArrowKnockbackStrength extends SimplePropertyExpression<Projectile, Long> {
	
	static {
		register(ExprArrowKnockbackStrength.class, Long.class, "arrow knockback strength", "projectiles");
	}
	
	@Nullable
	@Override
	public Long convert(Projectile arrow) {
		return arrow instanceof AbstractArrow abstractArrow ? (long) abstractArrow.getKnockbackStrength() : null;
	}
	
	@Nullable
	@Override
	public Class<?>[] acceptChange(ChangeMode mode) {
		switch (mode) {
			case SET:
			case ADD:
			case RESET:
			case REMOVE:
				return CollectionUtils.array(Number.class);
			default:
				return null;
		}
	}
	
	@Override
	public void change(Event e, @Nullable Object[] delta, ChangeMode mode) {
		int strength = delta != null ? ((Number) delta[0]).intValue() : 0;
		switch (mode) {
			case REMOVE:
				for (Projectile entity : getExpr().getArray(e)) {
					if (entity instanceof AbstractArrow abstractArrow) {
						int dmg = abstractArrow.getKnockbackStrength() - strength;
						if (dmg < 0) dmg = 0;
						abstractArrow.setKnockbackStrength(dmg);
					}
				}
				break;
			case ADD:
				for (Projectile entity : getExpr().getArray(e)) {
					if (entity instanceof AbstractArrow abstractArrow) {
						int dmg = abstractArrow.getKnockbackStrength() + strength;
						if (dmg < 0) return;
						abstractArrow.setKnockbackStrength(dmg);
					}
				}
				break;
			case RESET:
			case SET:
				for (Projectile entity : getExpr().getArray(e)) {
					if (entity instanceof AbstractArrow abstractArrow)
						abstractArrow.setKnockbackStrength(strength);
				}
				break;
			default:
				assert false;
		}
	}
	
	@Override
	public Class<? extends Long> getReturnType() {
		return Long.class;
	}
	
	@Override
	protected String getPropertyName() {
		return "projectile knockback strength";
	}
	
}
