package org.skriptlang.skript.bukkit.globals;

import org.skriptlang.skript.addon.AddonModule;
import org.skriptlang.skript.addon.HierarchicalAddonModule;
import org.skriptlang.skript.addon.SkriptAddon;

public class GlobalsModule extends HierarchicalAddonModule {

	public GlobalsModule(AddonModule parentModule) {
		super(parentModule);
	}

	@Override
	public String name() {
		return "globals";
	}

	@Override
	protected void initSelf(SkriptAddon addon) {
		GlobalFileRegistry globalFileRegistry = new GlobalFileRegistry();
		addon.storeRegistry(GlobalFileRegistry.class, globalFileRegistry);

		globalFileRegistry.registerGlobal(new GlobalOptions(addon));
	}

	@Override
	protected void loadSelf(SkriptAddon addon) {
	}

}
