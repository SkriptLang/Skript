package org.skriptlang.skript.test.elements.structures;

import ch.njol.skript.Skript;
import ch.njol.skript.config.SectionNode;
import ch.njol.skript.doc.NoDoc;
import ch.njol.skript.lang.Literal;
import org.skriptlang.skript.common.options.OptionRegistry;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.UnknownNullability;
import org.skriptlang.skript.lang.entry.EntryContainer;
import org.skriptlang.skript.lang.structure.Structure;
import org.skriptlang.skript.registration.SyntaxInfo;
import org.skriptlang.skript.registration.SyntaxRegistry;

@NoDoc
public class StructGlobalOptions extends Structure {

	public static void register(SyntaxRegistry syntaxRegistry) {
		syntaxRegistry.register(SyntaxRegistry.STRUCTURE,
			SyntaxInfo.Structure.simple(StructGlobalOptions.class, StructGlobalOptions::new, "global options")
		);
	}

	@Override
	public boolean init(Literal<?>[] args, int matchedPattern, ParseResult parseResult, @UnknownNullability EntryContainer entryContainer) {
		SectionNode node = entryContainer.getSource();
		node.convertToEntries(-1);
		OptionRegistry optionRegistry = Skript.instance().registry(OptionRegistry.class);
		optionRegistry.loadGlobalOptions(node);
		return true;
	}

	@Override
	public boolean load() {
		return true;
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		return "global options";
	}

}
