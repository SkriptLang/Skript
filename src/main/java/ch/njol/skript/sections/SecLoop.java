package ch.njol.skript.sections;

import ch.njol.skript.Skript;
import ch.njol.skript.SkriptAPIException;
import ch.njol.skript.config.SectionNode;
import ch.njol.skript.doc.Description;
import ch.njol.skript.doc.Example;
import ch.njol.skript.doc.Name;
import ch.njol.skript.doc.Since;
import ch.njol.skript.lang.*;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.lang.parser.ParserInstance;
import ch.njol.skript.lang.util.ContainerExpression;
import ch.njol.skript.lang.util.SimpleExpression;
import ch.njol.skript.registrations.Feature;
import ch.njol.skript.util.Container;
import ch.njol.skript.util.Container.ContainerType;
import ch.njol.skript.util.LiteralUtils;
import ch.njol.skript.variables.HintManager;
import ch.njol.util.Kleenean;
import com.google.common.collect.PeekingIterator;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.UnknownNullability;

import java.util.*;

@Name("Loop")
@Description({
	"Loop sections repeat their code with multiple values.",
	"",
	"A loop will loop through all elements of the given expression, e.g. all players, worlds, items, etc. " +
		"The conditions & effects inside the loop will be executed for every of those elements, " +
		"which can be accessed with ‘loop-<what>’, e.g. <code>send \"hello\" to loop-player</code>. " +
		"When a condition inside a loop is not fulfilled the loop will start over with the next element of the loop. " +
		"You can however use <code>stop loop</code> to exit the loop completely and resume code execution after the end of the loop.",
	"",
	"<b>Loopable Values</b>",
	"All expressions that represent more than one value, e.g. ‘all players’, ‘worlds’, " +
		"etc., as well as list variables, can be looped. You can also use a list of expressions, e.g. <code>loop the victim " +
		"and the attacker</code>, to execute the same code for only a few values.",
	"",
	"<b>List Variables</b>",
	"When looping list variables, you can also use <code>loop-index</code> in addition to <code>loop-value</code> inside " +
		"the loop. <code>loop-value</code> is the value of the currently looped variable, and <code>loop-index</code> " +
		"is the last part of the variable's name (the part where the list variable has its asterisk *)."
})
@Example("""
	loop all players:
		send "Hello %loop-player%!" to loop-player
	""")
@Example("""
	loop items in player's inventory:
		if loop-item is dirt:
			set loop-item to air
	""")
@Example("""
	loop 10 times:
		send title "%11 - loop-value%" and subtitle "seconds left until the game begins" to player for 1 second # 10, 9, 8 etc.
		wait 1 second
	""")
@Example("""
	loop {Coins::*}:
		set {Coins::%loop-index%} to loop-value + 5 # Same as "add 5 to {Coins::%loop-index%}" where loop-index is the uuid of " +
		"the player and loop-value is the number of coins for the player
	""")
@Example("""
	loop shuffled (integers between 0 and 8):
		if all:
			previous loop-value = 1
			loop-value = 4
			next loop-value = 8
		then:
			kill all players
	""")
@Since("1.0")
public class SecLoop extends LoopSection {

	static {
		Skript.registerSection(SecLoop.class, "loop %objects%");
	}

	protected @UnknownNullability Expression<?> expression;

	private final Map<Event, RunState> states = new WeakHashMap<>();

	protected @Nullable TriggerItem actualNext;
	protected boolean guaranteedToLoop;
	private boolean loopPeeking;
	protected boolean keyed;

	@Override
	@SuppressWarnings("unchecked")
	public boolean init(Expression<?>[] exprs,
						int matchedPattern,
						Kleenean isDelayed,
						ParseResult parseResult,
						SectionNode sectionNode,
						List<TriggerItem> triggerItems) {
		this.expression = LiteralUtils.defendExpression(exprs[0]);
		if (!LiteralUtils.canInitSafely(expression)) {
			Skript.error("Can't understand this loop: '" + parseResult.expr.substring(5) + "'");
			return false;
		}

		if (!(expression instanceof Variable) && Container.class.isAssignableFrom(expression.getReturnType())) {
			ContainerType type = expression.getReturnType().getAnnotation(ContainerType.class);
			if (type == null)
				throw new SkriptAPIException(expression.getReturnType().getName() + " implements Container but is missing the required @ContainerType annotation");
			this.expression = new ContainerExpression((Expression<? extends Container<?>>) expression, type.value());
		}

		ParserInstance parser = getParser();
		if (parser.hasExperiment(Feature.QUEUES) // Todo: change this if other iterable things are added
			&& expression.isSingle()
			&& (expression instanceof Variable<?> || expression.canReturn(Iterable.class))) {
			// Some expressions return one thing but are potentially iterable anyway, e.g. queues
			this.expression = new IterableSingleExpression(expression);
		} else if (expression.isSingle()) {
			Skript.error("Can't loop '" + expression + "' because it's only a single value");
			return false;
		}
		loopPeeking = exprs[0].supportsLoopPeeking();

		guaranteedToLoop = guaranteedToLoop(expression);
		keyed = KeyedIterableExpression.canIterateWithKeys(expression);
		parser.getHintManager().withMode(HintManager.Mode.LENIENT, () -> loadOptionalCode(sectionNode));
		this.setInternalNext(this);

		return true;
	}

	@Override
	protected @Nullable TriggerItem walk(Event event) {
		RunState state = states.get(event);
		Iterator<?> iter = state != null ? state.iterator : null;
		if (iter == null) {
			iter = keyed
				? ((KeyedIterableExpression<?>) expression).keyedIterator(event)
				: expression.iterator(event);
			if (iter != null && iter.hasNext()) {
				if (state == null) {
					state = new RunState();
					states.put(event, state);
				}
				state.iterator = iter;
			} else {
				iter = null;
			}
		}

		Object nextValue = state != null ? state.next : null;
		if (iter == null || (!iter.hasNext() && nextValue == null)) {
			exit(event);
			debug(event, false);
			return actualNext;
		} else {
			state.previous = state.current;
			if (nextValue != null) {
				advance(state, event, nextValue);
				state.next = null;
			} else if (iter.hasNext()) {
				advance(state, event, iter.next());
			}
			return walk(event, true);
		}
	}

	private void advance(RunState state, Event event, Object value) {
		state.current = value;
		state.counter++;
		this.store(event, value);
	}

	/**
	 * Called for each element, after it has become the current loop-value and the loop counter has been incremented.
	 * Subclasses can override this to expose the element elsewhere, e.g. in variables.
	 *
	 * @param event the event the loop is running in
	 * @param next the new current element
	 */
	protected void store(Event event, Object next) {
	}

	@Override
	public @Nullable ExecutionIntent executionIntent() {
		return guaranteedToLoop ? triggerExecutionIntent() : null;
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		return "loop " + expression.toString(event, debug);
	}

	public @Nullable Object getCurrent(Event event) {
		RunState state = states.get(event);
		return state != null ? state.current : null;
	}

	public @Nullable Object getNext(Event event) {
		if (!loopPeeking)
			return null;
		RunState state = states.get(event);
		if (state == null)
			return null;
		if (state.next != null) {
			return state.next;
		}
		Iterator<?> iter = state.iterator;
		if (iter == null || !iter.hasNext())
			return null;
		if (iter instanceof PeekingIterator<?> peekingIterator)
			return peekingIterator.peek();
		state.next = iter.next();
		return state.next;
	}

	public @Nullable Object getPrevious(Event event) {
		RunState state = states.get(event);
		return state != null ? state.previous : null;
	}

	@Override
	public long getLoopCounter(Event event) {
		RunState state = states.get(event);
		return state != null ? state.counter : 1L;
	}

	public Expression<?> getLoopedExpression() {
		return expression;
	}

	public boolean isKeyedLoop() {
		return keyed;
	}

	@Override
	public SecLoop setNext(@Nullable TriggerItem next) {
		actualNext = next;
		return this;
	}

	/**
	 * @see LoopSection#setNext(TriggerItem)
	 */
	protected void setInternalNext(TriggerItem item) {
		super.setNext(item);
	}

	@Nullable
	@Override
	public TriggerItem getActualNext() {
		return actualNext;
	}

	@Override
	public void exit(Event event) {
		states.remove(event);
		super.exit(event);
	}

	protected static boolean guaranteedToLoop(Expression<?> expression) {
		// If the expression is a literal, it's guaranteed to loop if it has at least one value
		if (expression instanceof Literal<?> literal)
			return literal.getAll().length > 0;

		// If the expression isn't a list, then we can't guarantee that it will loop
		if (!(expression instanceof ExpressionList<?> list))
			return false;

		// If the list is an OR list (a, b or c), then it's guaranteed to loop iff all its values are guaranteed to loop
		if (!list.getAnd()) {
			for (Expression<?> expr : list.getExpressions()) {
				if (!guaranteedToLoop(expr))
					return false;
			}
			return true;
		}

		// If the list is an AND list (a, b and c), then it's guaranteed to loop if any of its values are guaranteed to loop
		for (Expression<?> expr : list.getExpressions()) {
			if (guaranteedToLoop(expr))
				return true;
		}

		// Otherwise, we can't guarantee that it will loop
		return false;
	}

	public boolean supportsPeeking() {
		return loopPeeking;
	}

	public Expression<?> getExpression() {
		return expression;
	}

	/**
	 * Everything one run of this loop keeps between iterations, for one event.
	 */
	private static final class RunState {

		// null for iterableSingle loops, which create a new iterator each iteration
		@Nullable Iterator<?> iterator;
		@Nullable Object previous;
		@Nullable Object current;
		@Nullable Object next;
		long counter;

	}

	protected static class IterableSingleExpression extends SimpleExpression<Object> {

		private final Expression<?> expression;

		public IterableSingleExpression(Expression<?> expression) {
			this.expression = expression;
		}

		@Override
		public boolean init(Expression<?>[] expressions, int matchedPattern, Kleenean isDelayed, ParseResult parseResult) {
			throw new UnsupportedOperationException();
		}

		@Override
		protected Object[] get(Event event) {
			throw new UnsupportedOperationException();
		}

		@Override
		public @Nullable Iterator<?> iterator(Event event) {
			return switch (expression.getSingle(event)) {
				case Container<?> container -> container.containerIterator();
				case Iterable<?> iterable -> iterable.iterator();
				case null -> null;
				case Object object -> Collections.singleton(object).iterator();
			};
		}

		@Override
		public boolean isSingle() {
			return false;
		}

		@Override
		public Class<?> getReturnType() {
			return Object.class;
		}

		@Override
		public String toString(@Nullable Event event, boolean debug) {
			return expression.toString(event, debug);
		}

	}

}
