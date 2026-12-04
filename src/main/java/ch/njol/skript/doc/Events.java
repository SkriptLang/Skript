package ch.njol.skript.doc;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import ch.njol.skript.lang.EventRestrictedSyntax;
import org.skriptlang.skript.bukkit.registration.BukkitSyntaxInfos;
import org.skriptlang.skript.docs.Documentation;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Events {

	/**
	 * A list of {@link Documentation#name()}s or {@link Documentation#id()}s of {@link BukkitSyntaxInfos.Event}s
	 *  that this syntax is useful for.
	 * Please note that this annotation is not needed if the syntax implements {@link EventRestrictedSyntax},
	 *  though it will take precedence.
	 */
	String[] value();

}
