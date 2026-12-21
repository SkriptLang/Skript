package org.skriptlang.skript.variables.storage;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Tests {@link LoadRequest}: checking prefixes, removing overlaps, and which names it covers.
 */
public class LoadRequestTest {

	@Test
	public void aPrefixMustEndWithTheSeparator() {
		assertThrows(IllegalArgumentException.class, () -> LoadRequest.of(List.of("a"), List.of()));
		assertThrows(IllegalArgumentException.class, () -> LoadRequest.of(List.of("a:"), List.of()));
		assertThrows(IllegalArgumentException.class, () -> LoadRequest.of(List.of("a::", "b"), List.of()));
	}

	@Test
	public void aPrefixCoversEveryDepthOfItsList() {
		LoadRequest request = LoadRequest.of(List.of("a::"), List.of());
		assertTrue(request.covers("a::b"));
		assertTrue(request.covers("a::b::c"));
		assertTrue(request.covers("a::"));
	}

	@Test
	public void aPrefixCoversNothingOutsideItsList() {
		LoadRequest request = LoadRequest.of(List.of("a::"), List.of());
		assertFalse("the list's parent variable is its own name", request.covers("a"));
		assertFalse(request.covers("ab"));
		assertFalse(request.covers("a:"));
		assertFalse(request.covers("a:;x"));
		assertFalse(request.covers("b::a::c"));
	}

	@Test
	public void aNameOnlyCoversItself() {
		LoadRequest request = LoadRequest.names(List.of("money"));
		assertTrue(request.covers("money"));
		assertFalse(request.covers("money::1"));
		assertFalse(request.covers("mone"));
		assertFalse(request.covers("Money"));
	}

	@Test
	public void prefixesInsideOthersAreDropped() {
		LoadRequest request = LoadRequest.of(List.of("a::b::", "c::", "a::", "a::b::c::", "ab::"), List.of());
		assertEquals(List.of("a::", "ab::", "c::"), request.prefixes());
	}

	@Test
	public void repeatedPrefixesAndNamesAreKeptOnce() {
		LoadRequest request = LoadRequest.of(List.of("a::", "a::"), List.of("x", "x"));
		assertEquals(List.of("a::"), request.prefixes());
		assertEquals(Set.of("x"), request.names());
	}

	@Test
	public void namesAPrefixCoversAreDropped() {
		LoadRequest request = LoadRequest.of(List.of("a::"), List.of("a::1", "a::b::2", "a", "ab", "x"));
		assertEquals(Set.of("a", "ab", "x"), request.names());
		assertTrue("a dropped name is still covered", request.covers("a::1"));
	}

	@Test
	public void anEmptyRequestCoversNothing() {
		LoadRequest request = LoadRequest.of(List.of(), List.of());
		assertTrue(request.isEmpty());
		assertFalse(request.covers(""));
		assertFalse(request.covers("a"));
		assertFalse(LoadRequest.names(List.of("a")).isEmpty());
	}

	@Test
	public void theCollectionsCantBeChanged() {
		LoadRequest request = LoadRequest.of(List.of("a::"), List.of("x"));
		assertThrows(UnsupportedOperationException.class, () -> request.prefixes().add("b::"));
		assertThrows(UnsupportedOperationException.class, () -> request.names().add("y"));
	}

	@Test
	public void changingTheGivenCollectionsDoesntChangeTheRequest() {
		List<String> prefixes = new ArrayList<>(List.of("a::"));
		List<String> names = new ArrayList<>(List.of("x"));
		LoadRequest request = LoadRequest.of(prefixes, names);
		prefixes.add("b::");
		names.add("y");
		assertEquals(List.of("a::"), request.prefixes());
		assertEquals(Set.of("x"), request.names());
	}

}
