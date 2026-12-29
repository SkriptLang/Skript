package org.skriptlang.skript.bukkit.command.custom;

import ch.njol.skript.SkriptConfig;
import ch.njol.skript.config.Config;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.skriptlang.skript.bukkit.command.custom.ScriptArgumentType.ScriptStringArgument;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;

public class ScriptArgumentTypeTest {

	private void setConfig(String value) {
		var inputStream = new ByteArrayInputStream(("enable lenient text arguments: " + value).getBytes(StandardCharsets.UTF_8));
		try {
			SkriptConfig.enableLenientStringArguments.set(new Config(inputStream, "config.sk", false, false, ":"), "");
		} catch (IOException e) {
			throw new RuntimeException(e);
		}
	}

	@Before
	public void setup() {
		setConfig("true");
	}

	@After
	public void cleanup() {
		setConfig("false");
	}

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
