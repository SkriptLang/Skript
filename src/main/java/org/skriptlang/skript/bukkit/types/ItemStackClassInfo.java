package org.skriptlang.skript.bukkit.types;

import ch.njol.skript.Skript;
import ch.njol.skript.aliases.Aliases;
import ch.njol.skript.aliases.ItemType;
import ch.njol.skript.bukkitutil.ItemUtils;
import ch.njol.skript.classes.Changer;
import ch.njol.skript.classes.Changer.ChangeMode;
import ch.njol.skript.classes.ClassInfo;
import ch.njol.skript.classes.Parser;
import ch.njol.skript.classes.Serializer;
import ch.njol.skript.expressions.base.EventValueExpression;
import ch.njol.skript.lang.ParseContext;
import ch.njol.util.coll.CollectionUtils;
import ch.njol.yggdrasil.Fields;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.WrittenBookContent;
import io.papermc.paper.text.Filtered;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.bukkit.item.book.BookUtils;
import org.skriptlang.skript.lang.properties.Property;
import org.skriptlang.skript.lang.properties.handlers.base.ExpressionPropertyHandler;

import java.io.StreamCorruptedException;
import java.util.Arrays;
import java.util.Map;

@ApiStatus.Internal
public class ItemStackClassInfo extends ClassInfo<ItemStack> {

	public ItemStackClassInfo() {
		super(ItemStack.class, "itemstack");
		this.user("items?", "item ?stacks?")
			.name("Item")
			.description("An item, e.g. a stack of torches, a furnace, or a wooden sword of sharpness 2. " +
					"Unlike <a href='#itemtype'>item type</a> an item can only represent exactly one item (e.g. an upside-down cobblestone stair facing west), " +
					"while an item type can represent a whole range of items (e.g. any cobble stone stairs regardless of direction).",
				"You don't usually need this type except when you want to make a command that only accepts an exact item.",
				"Please note that currently 'material' is exactly the same as 'item', i.e. can have an amount & enchantments.")
			.usage("<code>[<number> [of]] <alias> [of <enchantment> <level>]</code>, Where <alias> must be an alias that represents exactly one item " +
				"(i.e cannot be a general alias like 'sword' or 'plant')")
			.examples("set {_item} to type of the targeted block",
				"{_item} is a torch")
			.since("1.0")
			.after("number")
			.supplier(() -> Arrays.stream(Material.values())
				.filter(Material::isItem)
				.map(ItemStack::new)
				.iterator())
			.parser(new ItemStackParser())
			.cloner(ItemStack::clone)
			.serializer(new ItemStackSerializer())
			.defaultExpression(new EventValueExpression<>(ItemStack.class))
			.property(Property.AMOUNT,
				"The number of items in this stack. Can be set.",
				Skript.instance(),
				new ItemStackAmountHandler())
			.property(Property.TITLE,
				"An item's title. This currently only applies to signed books.",
				Skript.instance(),
				new ItemStackTitleHandler());
	}

	private static class ItemStackParser extends Parser<ItemStack> {
		//<editor-fold desc="item stack parser" defaultstate="collapsed">
		@Override
		public @Nullable ItemStack parse(final String s, final ParseContext context) {
			ItemType t = Aliases.parseItemType(s);
			if (t == null)
				return null;
			t = t.getItem();
			if (t.numTypes() != 1) {
				Skript.error("'" + s + "' represents multiple materials");
				return null;
			}

			final ItemStack i = t.getRandom();
			if (i == null) {
				Skript.error("'" + s + "' cannot represent an item");
				return null;
			}
			return i;
		}

		@Override
		public String toString(final ItemStack i, final int flags) {
			return ItemType.toString(i, flags);
		}

		@Override
		public String toVariableNameString(final ItemStack i) {
			final StringBuilder b = new StringBuilder("item:");
			b.append(i.getType().name());
			b.append(":").append(ItemUtils.getDamage(i));
			b.append("*").append(i.getAmount());

			for (Map.Entry<Enchantment, Integer> entry : i.getEnchantments().entrySet()) {
				b.append("#").append(entry.getKey().getKey());
				b.append(":").append(entry.getValue());
			}

			return b.toString();
		}
		//</editor-fold>
	}

	private static class ItemStackSerializer extends Serializer<ItemStack> {
		//<editor-fold desc="item stack serializer" defaultstate="collapsed">
		@Override
		public Fields serialize(ItemStack itemStack) {
			Fields fields = new Fields();
			if (itemStack.getType().isAir()) {
				fields.putPrimitive("isEmpty", true);
				return fields;
			}
			if (itemStack.getAmount() <= 0 || itemStack.getAmount() > 99) {
				fields.putPrimitive("amount", itemStack.getAmount());
				itemStack = itemStack.clone();
				itemStack.setAmount(1);
			}
			fields.putObject("data", itemStack.serializeAsBytes());
			return fields;
		}

		@Override
		protected ItemStack deserialize(Fields fields) throws StreamCorruptedException {
			//<editor-fold desc="legacy serialization" defaultstate="collapsed">
			if (fields.hasField("value")) {
				String value = fields.getObject("value", String.class);
				if (value == null) {
					throw new StreamCorruptedException();
				}
				var yamlConfig = new org.bukkit.configuration.file.YamlConfiguration();
				try {
					yamlConfig.loadFromString(value);
				} catch (org.bukkit.configuration.InvalidConfigurationException e) {
					throw new StreamCorruptedException();
				}
				return (ItemStack) yamlConfig.get("value");
			}
			//</editor-fold>

			if (fields.hasField("isEmpty")) {
				return ItemStack.empty();
			}

			byte[] data = fields.getObject("data", byte[].class);
			if (data == null) {
				throw new StreamCorruptedException();
			}
			ItemStack itemStack = ItemStack.deserializeBytes(data);

			if (fields.hasField("amount")) {
				itemStack.setAmount(fields.getPrimitive("amount", int.class));
			}

			return itemStack;
		}

		@Override
		public boolean mustSyncDeserialization() {
			return false;
		}

		@Override
		protected boolean canBeInstantiated() {
			return false;
		}
		//</editor-fold>
	}

	private static class ItemStackAmountHandler implements ExpressionPropertyHandler<ItemStack, Number> {
		//<editor-fold desc="amount property for item stacks" defaultstate="collapsed">
		@Override
		public Number convert(ItemStack itemStack) {
			return itemStack.getAmount();
		}

		@Override
		public Class<?> @Nullable [] acceptChange(Changer.ChangeMode mode) {
			if (mode == Changer.ChangeMode.SET)
				return new Class[] {Integer.class};
			return null;
		}

		@Override
		public void change(ItemStack itemStack, Object @Nullable [] delta, Changer.ChangeMode mode) {
			if (mode == Changer.ChangeMode.SET) {
				assert delta != null;
				itemStack.setAmount((Integer) delta[0]);
			}
		}

		@Override
		public @NotNull Class<Number> returnType() {
			return Number.class;
		}
		//</editor-fold>
	}

	private static class ItemStackTitleHandler implements ExpressionPropertyHandler<ItemStack, Component> {
		//<editor-fold desc="item type title handler" defaultstate="collapsed">
		@Override
		public @Nullable Component convert(ItemStack item) {
			if (item.hasData(DataComponentTypes.WRITTEN_BOOK_CONTENT)) {
				//noinspection ConstantConditions - checked via hasData
				return LegacyComponentSerializer.legacySection()
					.deserialize(item.getData(DataComponentTypes.WRITTEN_BOOK_CONTENT).title().raw());
			}
			return null;
		}

		@Override
		public Class<?> @Nullable [] acceptChange(ChangeMode mode) {
			return switch (mode) {
				case SET, DELETE, RESET -> CollectionUtils.array(Component.class);
				default -> null;
			};
		}

		@Override
		public void change(ItemStack item, Object @Nullable [] delta, ChangeMode mode) {
			boolean hasBookContent = item.hasData(DataComponentTypes.WRITTEN_BOOK_CONTENT);
			if (hasBookContent || item.getType() == Material.WRITTEN_BOOK) {
				String title = delta == null ? "" : LegacyComponentSerializer.legacySection().serialize((Component) delta[0]);
				if (title.length() > 32) { // 32 is the Minecraft limit
					title = title.substring(0, 32);
				}
				WrittenBookContent newContent;
				if (hasBookContent) {
					final String finalTitle = title;
					newContent = BookUtils.modifyWrittenContent(item.getData(DataComponentTypes.WRITTEN_BOOK_CONTENT),
						content -> content.title(finalTitle));
				} else {
					newContent = WrittenBookContent.writtenBookContent(Filtered.of(title, title), BookUtils.getDefaultAuthor(item)).build();
				}
				item.setData(DataComponentTypes.WRITTEN_BOOK_CONTENT, newContent);
			}
		}

		@Override
		public @NotNull Class<Component> returnType() {
			return Component.class;
		}
		//</editor-fold>
	}

}
