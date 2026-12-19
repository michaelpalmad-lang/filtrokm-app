package cl.filtrokm;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lee los textos visibles de la oferta y saca precio, km y minutos.
 * Formato Uber: "CLP18,904", "3 min (0.6 km)", "38 min (13.6 km)".
 * DiDi / inDrive: se suman todos los "X km" y "X min" que aparezcan.
 */
public class Parser {

    public static class Item {
        public String text;
        public int h; // alto en pantalla (sirve para elegir el precio, que es el texto más grande)
        public int y = -1; // posición vertical en pantalla (solo lectura de imagen)
        public boolean priceOnly; // línea suelta de la imagen: solo sirve para elegir el precio
        public Item(String t, int h) { this.text = t; this.h = h; }
        public Item(String t, int h, int y) { this.text = t; this.h = h; this.y = y; }
    }

    public static class Offer {
        public String app = "";
        public boolean ponTuPrecio;
        public String pago = ""; // "Tarjeta" / "Efectivo" // DiDi "Pon Tu Precio": el precio es lo que paga el pasajero
        public long price;
        public double km;
        public double min;
        public double pickupKm = -1;
        public double pickupMin = -1;
        public boolean valid;
        public int pairs;          // pares tiempo/distancia encontrados
        public boolean viaOcr;
        public double feePct = -1;   // inDrive: "X% de pago por servicio" de esta oferta
        public boolean hasAccept;    // la pantalla tiene "Aceptar por …" (detalle de solicitud)     // se completó leyendo la imagen de la pantalla
        public boolean tripMissing; // solo se encontró la recogida, no el viaje
        public boolean priceDoubt;  // el precio leído no tiene sentido para esa distancia
        public boolean partial() { return (pairs == 0 && min <= 0) || tripMissing || priceDoubt; } // datos incompletos o dudosos

        public double perKm() { return km > 0 ? price / km : 0; }
        public double perHour() { return min > 0 ? price / (min / 60.0) : 0; }
        public String sig() {
            return price + "|" + Math.round(km * 10) + "|" + Math.round(min) + "|" + ponTuPrecio + "|" + pago + "|" + feePct;
        }
    }

    // grupo1 = "+" (bono incluido, se ignora) · grupo2 = monto · grupo3 = "/km" "/h" (se ignora)
    static final Pattern MONEY = Pattern.compile(
            "(\\+\\s?)?(?:CLP|\\$)\\s?(\\d{1,3}(?:[.,\\u00A0\\u202F ]\\d{3})+(?:[.,]\\d{1,2})?|\\d+(?:[.,]\\d{1,2})?)(\\s?/\\s?(?:km|h|hr|min))?",
            Pattern.CASE_INSENSITIVE);

    // "1 h 5 min (40 km)" o "3 min (0.6 km)"
    static final Pattern PAIR = Pattern.compile(
            "(?:(\\d+)\\s*h(?:rs?|oras?)?\\s*)?(\\d+)\\s*min\\s*\\(\\s*(\\d+(?:[.,]\\d+)?)\\s*(km|metros?|mts?|m)\\s*\\)",
            Pattern.CASE_INSENSITIVE);

    // "13.2 km  33 min" (inDrive) o "A 900 m · 3 min"
    static final Pattern PAIR_KM_MIN = Pattern.compile(
            "(?<![\\d.,])(\\d+(?:[.,]\\d+)?)\\s*(km|metros?|mts?|m)\\b[\\s·•|,-]*(?:(\\d+)\\s*h(?:rs?|oras?)?\\s*)?(\\d+)\\s*min",
            Pattern.CASE_INSENSITIVE);

    // "12 min · 4,5 km"
    static final Pattern PAIR_MIN_KM = Pattern.compile(
            "(?<![\\d+])(?:(\\d+)\\s*h(?:rs?|oras?)?\\s*)?(\\d+)\\s*min\\.?[\\s·•|,-]*(\\d+(?:[.,]\\d+)?)\\s*(km|metros?|mts?|m)\\b",
            Pattern.CASE_INSENSITIVE);

    static final Pattern KM = Pattern.compile(
            "(?<![\\d.,])(\\d+(?:[.,]\\d+)?)\\s*(km|metros?|mts?|m)\\b", Pattern.CASE_INSENSITIVE);

    static final Pattern MIN = Pattern.compile(
            "(?<![\\d+])(?:(\\d+)\\s*h(?:rs?|oras?)?\\s*)?(\\d+)\\s*min", Pattern.CASE_INSENSITIVE);

    public static String appName(String pkg) {
        if (pkg == null) return "";
        String p = pkg.toLowerCase(Locale.ROOT);
        if (p.contains("cabify")) return "Cabify";
        if (p.contains("uber")) return "Uber";
        if (p.contains("didi")) return "DiDi";
        if (p.contains("indriver") || p.contains("indrive")) return "inDrive";
        return pkg;
    }

    public static Offer parse(List<Item> raw) {
        List<Item> dist = new ArrayList<Item>();
        for (Item it : raw) if (!it.priceOnly) dist.add(it);
        List<Item> items = dedupe(dist);
        StringBuilder sb = new StringBuilder();
        for (Item it : items) sb.append(it.text).append('\n');
        String all = sb.toString();

        Offer o = new Offer();
        // el precio se elige también entre las líneas sueltas (el bloque del precio puede venir pegado a otras líneas)
        o.price = pickPrice(dedupe(raw), all);

        // pares tiempo/distancia, buscados dentro de cada texto y sin repetir
        List<double[]> pairs = new ArrayList<double[]>();
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (Item it : items) {
            String t = it.text;
            Matcher m = PAIR.matcher(t);
            boolean found = false;
            while (m.find()) { found = true; addPair(pairs, seen, m.group(1), m.group(2), m.group(3), m.group(4), it.y); }
            if (found) continue;
            m = PAIR_KM_MIN.matcher(t);
            while (m.find()) { found = true; addPair(pairs, seen, m.group(3), m.group(4), m.group(1), m.group(2), it.y); }
            if (found) continue;
            m = PAIR_MIN_KM.matcher(t);
            while (m.find()) { addPair(pairs, seen, m.group(1), m.group(2), m.group(3), m.group(4), it.y); }
        }
        if (pairs.isEmpty()) { // textos separados: "3 min" + "(0.6 km)"
            Matcher m = PAIR.matcher(all);
            while (m.find()) addPair(pairs, seen, m.group(1), m.group(2), m.group(3), m.group(4), -1);
        }

        // con lectura de imagen, ordenar por posición en pantalla: la recogida va arriba del viaje
        boolean allY = !pairs.isEmpty();
        for (double[] p : pairs) if (p.length < 3 || p[2] < 0) allY = false;
        if (allY) java.util.Collections.sort(pairs, new java.util.Comparator<double[]>() {
            public int compare(double[] a, double[] b) { return Double.compare(a[2], b[2]); }
        });
        if (!pairs.isEmpty()) {
            for (double[] p : pairs) { o.min += p[0]; o.km += p[1]; }
            if (pairs.size() >= 2) {
                int pi = 0;
                Matcher tl = Pattern.compile("~\\s*(\\d+(?:[.,]\\d+)?)\\s*(km|metros?|mts?|m)\\b", Pattern.CASE_INSENSITIVE).matcher(all);
                if (tl.find()) { // inDrive: "~2,7 km" es la distancia de recogida
                    double pk = dist(tl.group(1), tl.group(2));
                    for (int i = 0; i < pairs.size(); i++) if (Math.abs(pairs.get(i)[1] - pk) < 0.05) { pi = i; break; }
                }
                o.pickupMin = pairs.get(pi)[0]; o.pickupKm = pairs.get(pi)[1];
            }
        } else {
            List<Double> kms = new ArrayList<Double>();
            Matcher k = KM.matcher(all);
            while (k.find()) {
                double v = num(k.group(1));
                if (isMeters(k.group(2))) v /= 1000.0;
                kms.add(v);
                o.km += v;
            }
            if (kms.size() >= 2) o.pickupKm = kms.get(0);
            Matcher t = MIN.matcher(all);
            boolean firstMin = true;
            while (t.find()) {
                double v = (t.group(1) != null ? Integer.parseInt(t.group(1)) * 60 : 0) + Integer.parseInt(t.group(2));
                o.min += v;
                if (firstMin && kms.size() >= 2) { o.pickupMin = v; }
                firstMin = false;
            }
        }
        // inDrive: recogida = "~X km" de la tarjeta; viaje = etiqueta del mapa con otra distancia.
        // Se arma el total solo con esos dos, sin sumar nada repetido.
        Matcher tl3 = Pattern.compile("~\\s*(\\d+(?:[.,]\\d+)?)\\s*(km|metros?|mts?|m)\\b", Pattern.CASE_INSENSITIVE).matcher(all);
        if (tl3.find() && !pairs.isEmpty()) {
            double pk = dist(tl3.group(1), tl3.group(2));
            double[] pick = null, trip = null;
            for (double[] pp : pairs) {
                if (Math.abs(pp[1] - pk) < 0.05) { if (pick == null || pp[0] > pick[0]) pick = pp; }
                else if (trip == null || pp[1] > trip[1] + 0.05
                        || (Math.abs(pp[1] - trip[1]) < 0.05 && pp[0] > trip[0])) trip = pp;
            }
            if (trip != null) {
                o.pickupKm = pk;
                o.pickupMin = pick != null ? pick[0] : -1;
                o.km = pk + trip[1];
                o.min = (pick != null ? pick[0] : 0) + trip[0];
            }
        }
        o.pairs = pairs.size();
        // inDrive: si todos los pares encontrados son la recogida ("~X km"), falta el viaje
        Matcher tl2 = Pattern.compile("~\\s*(\\d+(?:[.,]\\d+)?)\\s*(km|metros?|mts?|m)\\b", Pattern.CASE_INSENSITIVE).matcher(all);
        if (tl2.find() && !pairs.isEmpty()) {
            double pk = dist(tl2.group(1), tl2.group(2));
            boolean other = false;
            for (double[] pp : pairs) if (Math.abs(pp[1] - pk) >= 0.05) other = true;
            if (!other) o.tripMissing = true;
        }
        Matcher fm = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*%\\s*de pago por servicio", Pattern.CASE_INSENSITIVE).matcher(all);
        if (fm.find()) o.feePct = num(fm.group(1));
        o.hasAccept = all.toLowerCase(Locale.ROOT).contains("aceptar por");
        String low = all.toLowerCase(Locale.ROOT);
        o.ponTuPrecio = low.contains("pon tu precio");
        if (low.contains("efectivo") || low.contains("efecti")) o.pago = "Efectivo";
        else if (low.contains("tarjeta") || low.contains("pago en línea") || low.contains("pago móvil")) o.pago = "Tarjeta";
        o.valid = o.price > 0 && o.km > 0.05;
        checkPrice(o);
        return o;
    }

    static void addPair(List<double[]> pairs, java.util.HashSet<String> seen, String h, String mi, String dist, String unit, int y) {
        double min = (h != null ? Integer.parseInt(h) * 60 : 0) + Integer.parseInt(mi);
        double km = num(dist);
        if (isMeters(unit)) km /= 1000.0;
        if (km <= 0 || km > 300 || min > 600) return;
        String key = Math.round(min) + "|" + Math.round(km * 10);
        if (seen.add(key)) pairs.add(new double[]{min, km, y});
    }

    /** Quita textos repetidos y contenedores que solo repiten el texto de sus hijos. */
    static List<Item> dedupe(List<Item> raw) {
        LinkedHashMap<String, Item> uniq = new LinkedHashMap<String, Item>();
        for (Item it : raw) {
            if (it.text == null) continue;
            String t = it.text.trim();
            if (t.isEmpty()) continue;
            Item prev = uniq.get(t);
            if (prev == null) { Item n = new Item(t, it.h, it.y); n.priceOnly = it.priceOnly; uniq.put(t, n); }
            else if (it.h > prev.h) { prev.h = it.h; if (it.y >= 0) prev.y = it.y; }
        }
        List<Item> list = new ArrayList<Item>(uniq.values());
        List<Item> out = new ArrayList<Item>();
        for (Item a : list) {
            int contained = 0;
            if (a.text.length() >= 12) {
                for (Item b : list) {
                    if (b != a && b.text.length() >= 3 && b.text.length() < a.text.length() && a.text.contains(b.text)) {
                        contained++;
                        if (contained >= 2) break;
                    }
                }
            }
            if (contained < 2) out.add(a);
        }
        return out;
    }

    /** El precio es el monto más grande en pantalla (no "+bono", no "$/km"). */
    static final Pattern BARE_PRICE = Pattern.compile("^[$S§]?\\s?(\\d{1,3}(?:[.,]\\d{3})+)(?![\\d.,])");

    /** Lo que viene después del monto indica que es un extra ya incluido, no el precio. */
    static boolean isExtra(String after) {
        String a = after.trim().toLowerCase(Locale.ROOT);
        return a.startsWith("de ") || a.startsWith("al pasar") || a.startsWith("incluido") || a.startsWith("extra");
    }

    /** Si da menos de $150 por km bruto, casi seguro se leyó mal el precio. */
    static void checkPrice(Offer o) {
        o.priceDoubt = o.price > 0 && o.km > 0.5 && o.price / o.km < 150;
    }

    static long pickPrice(List<Item> items, String all) {
        long best = 0;
        int bestH = -1;
        for (Item it : items) {
            if (it.text.length() > 40) continue;
            Matcher mm = MONEY.matcher(it.text);
            while (mm.find()) {
                if (mm.group(1) != null || mm.group(3) != null) continue;
                if (isExtra(it.text.substring(mm.end()))) continue; // "$800 de tarifa base dinámica", etc.
                long v = money(mm.group(2));
                if (v < 300) continue;
                if (it.h > bestH) { best = v; bestH = it.h; }
            }
            // precio grande en la imagen sin "$" reconocido (ej. "S4.100" o "4.100 41,5x")
            if (it.y >= 0) {
                Matcher bare = BARE_PRICE.matcher(it.text.trim());
                if (bare.find() && !isExtra(it.text.trim().substring(bare.end()))) {
                    long v = money(bare.group(1));
                    if (v >= 300 && it.h > bestH) { best = v; bestH = it.h; }
                }
            }
        }
        if (best == 0) {
            Matcher mm = MONEY.matcher(all);
            while (mm.find()) {
                if (mm.group(1) != null || mm.group(3) != null) continue;
                if (isExtra(all.substring(mm.end()))) continue;
                long v = money(mm.group(2));
                if (v >= 300) return v;
            }
        }
        return best;
    }

    static final Pattern LABEL = Pattern.compile(
            "^(\\d+)\\s*min\\.?\\s+(\\d+(?:[.,]\\d+)?)\\s*(km|metros?|mts?|m)$", Pattern.CASE_INSENSITIVE);
    static final Pattern TILDE = Pattern.compile("^[~∼\\-–]\\s*(\\d+(?:[.,]\\d+)?)\\s*(km|metros?|mts?|m)$", Pattern.CASE_INSENSITIVE);

    /**
     * inDrive: los km salen SOLO de las dos etiquetas del mapa ("N min" sobre "X km"),
     * que están por encima del precio. Total = suma de las dos. Si falta una → incompleto.
     */
    public static Offer parseInDrive(List<Item> items) {
        Offer o = parse(items); // precio, forma de pago, % de servicio, etc.
        // altura del precio en la imagen: las etiquetas del mapa están más arriba
        int priceY = Integer.MAX_VALUE, priceH = 0;
        for (Item it : items) {
            if (it.y >= 0 && isPrice(it.text) && it.h > priceH) { priceH = it.h; priceY = it.y; }
        }
        Double tilde = null;
        for (Item it : items) { // primero lo que entrega la accesibilidad (más confiable)
            Matcher m = TILDE.matcher(it.text.trim());
            if (it.y < 0 && m.find()) { tilde = dist(m.group(1), m.group(2)); break; }
        }
        if (tilde == null) for (Item it : items) {
            Matcher m = TILDE.matcher(it.text.trim());
            if (m.find()) { tilde = dist(m.group(1), m.group(2)); break; }
        }
        List<double[]> labels = new ArrayList<double[]>();
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (Item it : items) {
            if (it.y < 0 || it.y >= priceY) continue;
            Matcher m = LABEL.matcher(it.text.trim());
            if (!m.find()) continue;
            double min = Integer.parseInt(m.group(1));
            double km = num(m.group(2));
            if (isMeters(m.group(3))) km /= 1000.0;
            if (km <= 0 || km > 300 || min > 600) continue;
            if (seen.add(Math.round(min) + "|" + Math.round(km * 10))) labels.add(new double[]{min, km});
        }
        o.pairs = labels.size();
        o.tripMissing = false;
        o.pickupKm = -1; o.pickupMin = -1;
        if (labels.size() == 2) {
            o.km = labels.get(0)[1] + labels.get(1)[1];
            o.min = labels.get(0)[0] + labels.get(1)[0];
            if (tilde != null) for (double[] l : labels) if (Math.abs(l[1] - tilde) < 0.05) { o.pickupKm = l[1]; o.pickupMin = l[0]; }
        } else if (labels.size() > 2 && tilde != null) {
            double[] pick = null, trip = null;
            for (double[] l : labels) {
                if (Math.abs(l[1] - tilde) < 0.05) { if (pick == null) pick = l; }
                else if (trip == null || l[1] > trip[1]) trip = l;
            }
            if (pick != null && trip != null) {
                o.km = pick[1] + trip[1]; o.min = pick[0] + trip[0];
                o.pickupKm = pick[1]; o.pickupMin = pick[0];
            } else { o.tripMissing = true; o.km = tilde; o.min = 0; }
        } else {
            o.tripMissing = true; // falta una etiqueta: no se da veredicto
            o.km = tilde != null ? tilde : (labels.isEmpty() ? 0 : labels.get(0)[1]);
            o.min = 0;
        }
        o.valid = o.price > 0 && o.km > 0.05;
        checkPrice(o);
        return o;
    }

    /** ¿La pantalla es una lista de viajes ("Centro de viajes" de DiDi)? */
    public static boolean isListScreen(List<Item> items) {
        for (Item it : items) {
            String t = it.text.toLowerCase(Locale.ROOT);
            if (t.contains("elige un viaje") || t.contains("centro de viajes")) return true;
        }
        return false;
    }

    /**
     * En una lista de viajes, deja solo la primera tarjeta completa de arriba:
     * desde su precio (con la etiqueta de encima) hasta su botón "Aceptar".
     */
    public static List<Item> firstCard(List<Item> items) {
        List<Item> ys = new ArrayList<Item>();
        for (Item it : items) if (it.y >= 0) ys.add(it);
        int maxH = 0;
        for (Item it : ys) if (isPrice(it.text)) maxH = Math.max(maxH, it.h);
        if (maxH == 0) return items;
        List<Item> prices = new ArrayList<Item>();
        for (Item it : ys) if (isPrice(it.text) && it.h >= maxH * 0.75) prices.add(it);
        java.util.Collections.sort(prices, new java.util.Comparator<Item>() {
            public int compare(Item a, Item b) { return a.y - b.y; }
        });
        for (Item p : prices) {
            int acc = Integer.MAX_VALUE;
            for (Item it : ys) {
                String t = it.text.trim().toLowerCase(Locale.ROOT);
                if (t.startsWith("aceptar") && it.y > p.y && it.y < acc) acc = it.y;
            }
            if (acc == Integer.MAX_VALUE) continue;
            int top = p.y - (int) (p.h * 1.6);
            List<Item> out = new ArrayList<Item>();
            for (Item it : ys) if (it.y >= top && it.y <= acc) out.add(it);
            return out;
        }
        return items;
    }

    static boolean isPrice(String t) {
        Matcher m = MONEY.matcher(t);
        while (m.find()) if (m.group(1) == null && m.group(3) == null && money(m.group(2)) >= 300) return true;
        return false;
    }

    static long money(String s) {
        s = s.trim();
        if (s.matches(".*[.,]\\d{1,2}$") && !s.matches("\\d{1,3}[.,]\\d{3}")) s = s.replaceAll("[.,]\\d{1,2}$", ""); // decimales
        String d = s.replaceAll("\\D", "");
        if (d.isEmpty()) return 0;
        try { return Long.parseLong(d); } catch (Exception e) { return 0; }
    }

    /** "m", "mt", "mts", "metro", "metros" = metros; "km" = kilómetros */
    static boolean isMeters(String unit) { return unit != null && !unit.toLowerCase(Locale.ROOT).startsWith("k"); }

    static double dist(String n, String unit) { return isMeters(unit) ? num(n) / 1000.0 : num(n); }

    static double num(String s) {
        try { return Double.parseDouble(s.replace(',', '.')); } catch (Exception e) { return 0; }
    }

    // ---------- formato chileno ----------
    static final NumberFormat CL = NumberFormat.getIntegerInstance(new Locale("es", "CL"));

    public static String clp(double v) { return "$" + CL.format(Math.round(v)).replace(',', '.'); }

    public static String km(double v) { return String.format(Locale.ROOT, "%.1f", v).replace('.', ','); }

    public static String mins(double v) {
        int t = (int) Math.round(v);
        if (t >= 60) return (t / 60) + " h " + (t % 60) + " min";
        return t + " min";
    }
}
