package org.skriptlang.skript.common.options;

import org.skriptlang.skript.addon.AddonModule;
import org.skriptlang.skript.addon.HierarchicalAddonModule;
import org.skriptlang.skript.addon.SkriptAddon;

public class OptionsModule extends HierarchicalAddonModule {

	public OptionsModule(AddonModule parentModule) {
		super(parentModule);
	}

	@Override
	public String name() {
		return "options";
	}

	@Override
	protected void initSelf(SkriptAddon addon) {
		addon.storeRegistry(OptionRegistry.class, new OptionRegistry());
	}

	@Override
	protected void loadSelf(SkriptAddon addon) {
	}

}
