package club.daishenghui.linefacet;

/** Runs before every page, service and receiver. */
public final class App extends android.app.Application {
    @Override public void onCreate(){super.onCreate();Vault.use(this);AppLog.use(this);Vault.protect(this);getSharedPreferences("linefacet",MODE_PRIVATE).edit().remove("device_imei").remove("device_mac").apply();}
}
