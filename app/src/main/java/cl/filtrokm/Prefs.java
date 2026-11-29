package cl.filtrokm;

import android.content.Context;
import android.content.SharedPreferences;

/** Configuración del usuario (filtros y apps a vigilar). */
public class Prefs {
    public static final String DEFAULT_PKGS =
            "com.cabify.driver\n" +
            "com.didiglobal.driver\n" +
            "com.didi.global.driver\n" +
            "sinet.startup.inDriver";

    public double minPerKm;
    public double minPerHour;
    public double maxPickupKm;   // 0 = sin filtro
    public double costPerKm;     // costo bencina por km (calculado)
    public double fuelPrice, fuelKmL; // precio litro y rendimiento km/l (0 = no descontar)
    public double comCabify, comDidi, comDidiPtp, comIndrive; // % comisión a descontar del precio mostrado
    public double retCabify, retDidi, retIndrive; // % retención boleta honorarios (Cabify/DiDi 15,25; inDrive no retiene)
    public String pkgs;
    public boolean appCabify, appDidi, appIndrive;
    public int overlayY;

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("filtrokm", Context.MODE_PRIVATE);
    }

    public static Prefs load(Context c) {
        SharedPreferences p = sp(c);
        // v1.3: inDrive cobra 10,6% + IVA sobre la comisión = 12,61% (recibo real)
        if (p.getInt("cfgVer", 1) < 3) {
            SharedPreferences.Editor e = p.edit().putInt("cfgVer", 3);
            if ("12".equals(p.getString("comIndrive", "12"))) e.putString("comIndrive", "12.61");
            e.apply();
        }
        Prefs r = new Prefs();
        r.minPerKm = getD(p, "minKm", 600);
        r.minPerHour = getD(p, "minHora", 13000);
        r.maxPickupKm = getD(p, "maxRecogida", 0);
        r.fuelPrice = getD(p, "precioLitro", 0);
        r.fuelKmL = getD(p, "rendimiento", 0);
        r.costPerKm = (r.fuelPrice > 0 && r.fuelKmL > 0) ? r.fuelPrice / r.fuelKmL : getD(p, "costoKm", 0);
        r.comCabify = getD(p, "comCabify", 0);
        r.comDidi = getD(p, "comDidi", 0);
        r.comDidiPtp = getD(p, "comDidiPtp", 15.33);
        r.comIndrive = getD(p, "comIndrive", 12.61);
        double retOld = getD(p, "retencion", 15.25);
        r.retCabify = getD(p, "retCabify", 15.25);
        r.retDidi = getD(p, "retDidi", retOld);
        r.retIndrive = getD(p, "retIndrive", 0);
        r.appCabify = p.getBoolean("appCabify", true);
        r.appDidi = p.getBoolean("appDidi", true);
        r.appIndrive = p.getBoolean("appIndrive", true);
        r.pkgs = p.getString("pkgs", DEFAULT_PKGS);
        r.overlayY = p.getInt("overlayY", 80);
        return r;
    }

    static double getD(SharedPreferences p, String k, double def) {
        try {
            return Double.parseDouble(p.getString(k, String.valueOf(def)).replace(',', '.'));
        } catch (Exception e) {
            return def;
        }
    }

    public double commission(String app, boolean ponTuPrecio) {
        if ("Cabify".equals(app)) return comCabify;
        if ("DiDi".equals(app)) return ponTuPrecio ? comDidiPtp : comDidi;
        if ("inDrive".equals(app)) return comIndrive;
        return 0;
    }

    public double retention(String app) {
        if ("Cabify".equals(app)) return retCabify;
        if ("DiDi".equals(app)) return retDidi;
        if ("inDrive".equals(app)) return retIndrive;
        return 0;
    }

    public boolean isTarget(String pkg) {
        if (pkg == null) return false;
        String lp = pkg.toLowerCase();
        if (lp.contains("ubercab")) return false; // Uber ya no se usa
        if (lp.contains("cabify")) return appCabify;
        if (lp.contains("didi")) return appDidi;
        if (lp.equals("sinet.startup.indriver") || lp.contains("indrive")) return appIndrive;
        for (String s : pkgs.split("[\\n,; ]+")) {
            s = s.trim();
            if (s.length() > 2 && pkg.equalsIgnoreCase(s)) return true;
        }
        return false;
    }
}
