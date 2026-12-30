package com.atakmap.android.reactive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;

import org.junit.Test;

public class BridgeRegistryTest {

    // Two classes with the same simple name in different "packages", the way
    // com.a.Bridge and com.b.Bridge would be.
    static class First {
        static class Bridge {}
    }

    static class Second {
        static class Bridge {}
    }

    static class MyBridge {}

    static class Atak {}

    static class Other {}

    // Legal Java class names the explicit-name rules would refuse.
    static class Sim$Bridge {}

    static class \u00c9metteur {}

    private static IllegalArgumentException expectThrows(Runnable r) {
        try {
            r.run();
        } catch (IllegalArgumentException e) {
            return e;
        }
        fail("expected IllegalArgumentException");
        return null;
    }

    @Test
    public void derivedNameIsSimpleNameWithLowerFirstLetter() {
        assertEquals("myBridge", BridgeRegistry.derivedName(new MyBridge()));
        assertEquals("atak", BridgeRegistry.derivedName(new Atak()));
    }

    @Test
    public void derivedNameIgnoresThePackage() {
        assertEquals(BridgeRegistry.derivedName(new First.Bridge()),
                BridgeRegistry.derivedName(new Second.Bridge()));
    }

    @Test
    public void jsNameIsUnderscorePrefixed() {
        assertEquals("_platformSim", BridgeRegistry.jsName("platformSim"));
    }

    @Test
    public void addReturnsTheJsName() {
        BridgeRegistry registry = new BridgeRegistry();
        assertEquals("_platformSim", registry.add("platformSim", new MyBridge()));
    }

    @Test
    public void validNamesAreAccepted() {
        BridgeRegistry registry = new BridgeRegistry();
        for (String name : Arrays.asList("a", "Z", "platformSim", "sim_2", "x9_y")) {
            registry.add(name, new Other());
        }
        assertEquals(5, registry.entries().size());
    }

    @Test
    public void invalidNamesAreRejected() {
        for (String name : Arrays.asList("", "_sim", "2sim", "my-bridge", "my.bridge",
                "my bridge", "sim$", "été")) {
            BridgeRegistry registry = new BridgeRegistry();
            IllegalArgumentException e = expectThrows(() -> registry.add(name, new Other()));
            assertTrue(e.getMessage(), e.getMessage().contains("\"" + name + "\""));
            assertTrue(registry.entries().isEmpty());
        }
    }

    @Test
    public void nullNameIsRejected() {
        BridgeRegistry registry = new BridgeRegistry();
        expectThrows(() -> registry.add(null, new Other()));
        assertTrue(registry.entries().isEmpty());
    }

    @Test
    public void nullBridgeIsRejected() {
        BridgeRegistry registry = new BridgeRegistry();
        expectThrows(() -> registry.add("sim", null));
        expectThrows(() -> BridgeRegistry.derivedName(null));
        assertTrue(registry.entries().isEmpty());
    }

    @Test
    public void atakIsReserved() {
        BridgeRegistry registry = new BridgeRegistry();
        IllegalArgumentException e = expectThrows(() -> registry.add("atak", new Other()));
        assertTrue(e.getMessage(), e.getMessage().contains("\"_atak\""));
        assertTrue(e.getMessage(), e.getMessage().contains("reserved"));
        assertTrue(e.getMessage(), e.getMessage().contains("built-in"));
        assertTrue(e.getMessage(), e.getMessage().contains(Other.class.getName()));
        assertTrue(registry.entries().isEmpty());
    }

    @Test
    public void classNamedAtakDerivesTheReservedName() {
        // The deprecated addBridge(Object) path: a class called Atak used to
        // replace the built-in bridge and blank the whole app.
        BridgeRegistry registry = new BridgeRegistry();
        Atak atak = new Atak();
        IllegalArgumentException e = expectThrows(
                () -> registry.addDerived(atak));
        assertTrue(e.getMessage(), e.getMessage().contains(Atak.class.getName()));
        assertTrue(registry.entries().isEmpty());
    }

    @Test
    public void duplicateExplicitNameIsRejectedNamingBothClasses() {
        BridgeRegistry registry = new BridgeRegistry();
        MyBridge first = new MyBridge();
        registry.add("sim", first);
        IllegalArgumentException e = expectThrows(() -> registry.add("sim", new Other()));
        assertTrue(e.getMessage(), e.getMessage().contains("\"_sim\""));
        assertTrue(e.getMessage(), e.getMessage().contains(MyBridge.class.getName()));
        assertTrue(e.getMessage(), e.getMessage().contains(Other.class.getName()));
        assertEquals(1, registry.entries().size());
        assertSame(first, registry.entries().get("_sim"));
    }

    @Test
    public void sameSimpleNameInDifferentPackagesIsRejectedNamingBothClasses() {
        BridgeRegistry registry = new BridgeRegistry();
        First.Bridge a = new First.Bridge();
        Second.Bridge b = new Second.Bridge();
        registry.addDerived(a);
        IllegalArgumentException e = expectThrows(
                () -> registry.addDerived(b));
        assertTrue(e.getMessage(), e.getMessage().contains("\"_bridge\""));
        assertTrue(e.getMessage(), e.getMessage().contains(First.Bridge.class.getName()));
        assertTrue(e.getMessage(), e.getMessage().contains(Second.Bridge.class.getName()));
        assertSame(a, registry.entries().get("_bridge"));
    }

    @Test
    public void explicitNameClashesWithDerivedName() {
        // addBridge(Object) first, then addBridge(String, Object) with the name it
        // derived, and the other way round.
        BridgeRegistry registry = new BridgeRegistry();
        MyBridge derived = new MyBridge();
        registry.addDerived(derived);
        IllegalArgumentException e = expectThrows(() -> registry.add("myBridge", new Other()));
        assertTrue(e.getMessage(), e.getMessage().contains(MyBridge.class.getName()));
        assertTrue(e.getMessage(), e.getMessage().contains(Other.class.getName()));

        BridgeRegistry reversed = new BridgeRegistry();
        reversed.add("myBridge", new Other());
        expectThrows(() -> reversed.addDerived(derived));
        assertEquals(1, reversed.entries().size());
    }

    @Test
    public void sameInstanceTwiceUnderOneNameLeavesOneEntry() {
        BridgeRegistry registry = new BridgeRegistry();
        MyBridge bridge = new MyBridge();
        registry.add("sim", bridge);
        expectThrows(() -> registry.add("sim", bridge));
        assertEquals(1, registry.entries().size());
    }

    @Test
    public void namesAreCaseSensitive() {
        BridgeRegistry registry = new BridgeRegistry();
        registry.add("sim", new MyBridge());
        registry.add("Sim", new Other());
        registry.add("Atak", new Other());
        assertEquals(3, registry.entries().size());
    }

    @Test
    public void entriesKeepRegistrationOrder() {
        BridgeRegistry registry = new BridgeRegistry();
        Object z = new Other();
        Object a = new MyBridge();
        Object m = new Other();
        registry.add("zeta", z);
        registry.add("alpha", a);
        try {
            registry.add("zeta", new Other());
        } catch (IllegalArgumentException expected) {
            // A refused duplicate must not disturb the order.
        }
        registry.add("mid", m);

        Map<String, Object> entries = registry.entries();
        assertEquals(Arrays.asList("_zeta", "_alpha", "_mid"),
                new ArrayList<>(entries.keySet()));
        assertEquals(Arrays.asList(z, a, m), new ArrayList<>(entries.values()));
    }

    @Test
    public void derivedNamesKeepWorkingOutsideTheExplicitNameRules() {
        // addBridge(Object) took any class name before, so a class with $ or a
        // non-ASCII letter must still register through the deprecated path.
        BridgeRegistry registry = new BridgeRegistry();
        assertEquals("_sim$Bridge", registry.addDerived(new Sim$Bridge()));
        assertEquals("_\u00e9metteur", registry.addDerived(new \u00c9metteur()));
        assertEquals(2, registry.entries().size());
        // The same names are still refused when passed explicitly.
        expectThrows(() -> new BridgeRegistry().add("sim$Bridge", new Other()));
        expectThrows(() -> new BridgeRegistry().add("\u00e9metteur", new Other()));
    }

    @Test
    public void anonymousClassIsRejectedOnTheDerivedPath() {
        BridgeRegistry registry = new BridgeRegistry();
        Object anonymous = new Object() {};
        IllegalArgumentException e = expectThrows(() -> registry.addDerived(anonymous));
        assertTrue(e.getMessage(), e.getMessage().contains("anonymous"));
        assertTrue(registry.entries().isEmpty());
    }

    @Test
    public void derivedNullBridgeIsRejected() {
        BridgeRegistry registry = new BridgeRegistry();
        expectThrows(() -> registry.addDerived(null));
        assertTrue(registry.entries().isEmpty());
    }

    @Test(expected = UnsupportedOperationException.class)
    public void entriesAreReadOnly() {
        BridgeRegistry registry = new BridgeRegistry();
        registry.entries().put("_sim", new Other());
    }

    static class AsyncBridge {
        @AsyncBridgeMethod
        public void load() {}
    }

    static class BadAsyncBridge {
        @AsyncBridgeMethod
        void load() {}
    }

    @Test
    public void asyncMethodsAreListedByJsName() {
        BridgeRegistry registry = new BridgeRegistry();
        registry.add("store", new AsyncBridge());
        registry.add("plain", new MyBridge());
        Map<String, ?> before = registry.asyncMethods();
        registry.addDerived(new AsyncBridge());
        assertEquals("a copy: the bridge thread reads it", "[_store]", before.keySet().toString());
        assertEquals("[_store, _asyncBridge]", registry.asyncMethods().keySet().toString());
    }

    @Test
    public void aBridgeWithAnUnusableAsyncMethodIsNotRegistered() {
        BridgeRegistry registry = new BridgeRegistry();
        expectThrows(() -> registry.add("bad", new BadAsyncBridge()));
        // The constructors that take bridges.
        expectThrows(() -> registry.addDerived(new BadAsyncBridge()));
        assertTrue(registry.entries().isEmpty());
        assertTrue(registry.asyncMethods().isEmpty());
    }
}
