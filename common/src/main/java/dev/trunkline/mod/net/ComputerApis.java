package dev.trunkline.mod.net;

import dan200.computercraft.api.lua.IComputerSystem;
import dan200.computercraft.api.lua.ILuaAPI;
import dan200.computercraft.api.lua.LuaFunction;
import dev.trunkline.luabridge.TrunklineLuaApi;

/** What every computer gets when CC creates it. */
public final class ComputerApis {
    private ComputerApis() {
    }

    /** No globals: it only tells the network which computers are running, so that events can reach them. */
    public static ILuaAPI session(IComputerSystem computer) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return null;
        int id = computer.getID();
        // A new computer object is off until its APIs start.
        if (!service.computerRunning(id)) service.engine().host(id).stop();
        return new Session(service, id, computer);
    }

    public static final class Session implements ILuaAPI {
        private final NetworkService service;
        private final int id;
        private final IComputerSystem computer;

        private Session(NetworkService service, int id, IComputerSystem computer) {
            this.service = service;
            this.id = id;
            this.computer = computer;
        }

        @Override
        public String[] getNames() {
            return new String[0];
        }

        @Override
        public void startup() {
            service.computerStarted(id, computer);
        }

        @Override
        public void shutdown() {
            service.computerStopped(id, computer);
        }

        /** CC warns about APIs without functions. With no names, no program can reach this one. */
        @LuaFunction
        public final int computerId() {
            return id;
        }
    }

    /** The {@code trunkline} global. Without a usable network the computer has no interfaces. */
    public static ILuaAPI global(IComputerSystem computer) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return new TrunklineLuaApi();
        return new TrunklineLuaApi(service.engine(), computer.getID());
    }
}
