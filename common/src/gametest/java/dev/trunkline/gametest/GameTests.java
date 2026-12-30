package dev.trunkline.gametest;

import dev.trunkline.mod.net.PersistenceGameTests;
import dev.trunkline.mod.net.StorageGameTests;
import dev.trunkline.mod.voice.VoiceGameTests;
import java.util.List;

/**
 * What both loaders register: every GameTest class of the mod, and the structure each test is placed in.
 *
 * <p>NeoForge takes {@link #CLASSES} as it is. Fabric names the same classes as {@code fabric-gametest} entry
 * points in {@code fabric/src/gametest/resources/fabric.mod.json}; a unit test (GameTestListTest) keeps the two
 * lists and the sources in step, so a new test class is added here and there.
 */
public final class GameTests {
    /** An empty 8 x 8 x 8 space (data/trunkline/structure/empty.nbt), the same on both loaders. */
    public static final String EMPTY_STRUCTURE = "trunkline:empty";

    public static final List<Class<?>> CLASSES = List.of(
            SmokeGameTests.class,
            BlockGameTests.class,
            CableGameTests.class,
            PatchCableGameTests.class,
            ColourGameTests.class,
            WallPhoneGameTests.class,
            BlockTableGameTests.class,
            NetworkGameTests.class,
            RackGameTests.class,
            SliceGameTests.class,
            PersistenceGameTests.class,
            DeviceGameTests.class,
            ScreenGameTests.class,
            ServiceScreenGameTests.class,
            PhoneGameTests.class,
            CellGameTests.class,
            CallFeatureGameTests.class,
            ConfirmGameTests.class,
            PhoneScreenGameTests.class,
            WirelessGameTests.class,
            WirelessScreenGameTests.class,
            AssetGameTests.class,
            LightGameTests.class,
            ConditionGameTests.class,
            ApiGameTests.class,
            AdminGameTests.class,
            DemoGameTests.class,
            PlanGameTests.class,
            AuditGameTests.class,
            FaxGameTests.class,
            PhoneServiceGameTests.class,
            StorageGameTests.class,
            VoiceGameTests.class,
            BillingGameTests.class,
            LockerGameTests.class,
            IdentityGameTests.class,
            WebAppGameTests.class,
            PhoneAppGameTests.class,
            ManifestGameTests.class,
            DeviceStateGameTests.class,
            ClearingGameTests.class,
            WrenchGameTests.class,
            RobustGameTests.class,
            SimGameTests.class,
            ApiShapesGameTests.class,
            LockGameTests.class,
            NameGameTests.class,
            ManagedGameTests.class,
            ProgramControlGameTests.class,
            MachineProgramGameTests.class,
            OwnerGameTests.class,
            ProviderGameTests.class,
            PrintServerGameTests.class,
            PeeringGameTests.class,
            ExampleServerGameTests.class,
            ShopGameTests.class,
            WirelessOwnerGameTests.class,
            RelayRightsGameTests.class,
            NetadminRightsGameTests.class,
            PhoneStoryGameTests.class);

    private GameTests() {
    }
}
