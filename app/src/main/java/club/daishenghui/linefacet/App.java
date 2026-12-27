package club.daishenghui.linefacet;

/** Runs before every page, service and receiver. */
public final class App extends android.app.Application {
    private static volatile App self;
    /** Application context for engine-side helpers (e.g. the camera) that run off any activity. */
    public static App get(){return self;}
    @Override public void onCreate(){self=this;super.onCreate();Vault.use(this);AppLog.use(this);Vault.protect(this);getSharedPreferences("linefacet",MODE_PRIVATE).edit().remove("device_imei").remove("device_mac").apply();}
}
