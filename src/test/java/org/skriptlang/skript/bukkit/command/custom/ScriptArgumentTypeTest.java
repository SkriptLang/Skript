package org.skriptlang.skript.bukkit.command.custom;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.Test;
import org.skriptlang.skript.bukkit.command.custom.ScriptArgumentType.ScriptStringArgument;

import static org.junit.Assert.assertEquals;

public class ScriptArgumentTypeTest {

	@Test
	public void scriptStringArgumentTest() throws CommandSyntaxException {
		StringReader reader = new StringReader("hello world");
		assertEquals("hello", ScriptStringArgument.string().parse(reader, null));
		assertEquals(5, reader.getCursor());
		reader.setCursor(0);
		assertEquals("hello", StringArgumentType.string().parse(reader));
		assertEquals(5, reader.getCursor());

		reader = new StringReader("hello%world");
		assertEquals("hello%world", ScriptStringArgument.string().parse(reader, null));
		assertEquals(reader.getTotalLength(), reader.getCursor());
		reader.setCursor(0);
		assertEquals("hello", StringArgumentType.string().parse(reader));
		assertEquals(5, reader.getCursor());

		reader = new StringReader("\"hello%' \\\"world\"");
		assertEquals("hello%' \"world", ScriptStringArgument.string().parse(reader, null));
		assertEquals(reader.getTotalLength(), reader.getCursor());
		reader.setCursor(0);
		assertEquals("hello%' \"world", StringArgumentType.string().parse(reader));
		assertEquals(reader.getTotalLength(), reader.getCursor());

		reader = new StringReader("'hello%\" \\'world'");
		assertEquals("hello%\" 'world", ScriptStringArgument.string().parse(reader, null));
		assertEquals(reader.getTotalLength(), reader.getCursor());
		reader.setCursor(0);
		assertEquals("hello%\" 'world", StringArgumentType.string().parse(reader));
		assertEquals(reader.getTotalLength(), reader.getCursor());
	}

}
