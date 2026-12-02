package com.tandoorhouse.dashboard.ingest;

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.SAXParserFactory;
import java.nio.file.Path;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Fast spreadsheet scanning. .xlsx files are read with a SAX parser straight from the sheet XML and only the columns that were
 * asked for are kept (the POS export has ~2 million cells, most of them unused), which is several times faster than building a
 * cell object model. The workbook is read from a file on disk (never copied into memory): the Tandoor House export is ~86 MB / 1 million rows.
 */
public final class Sheets {
    private Sheets() {}

    /** One data row: look values up by column name. */
    public static final class Rec {
        private final Map<String, Integer> cols; private final Object[] cells; final int rowNum;
        public Rec(Map<String, Integer> cols, Object[] cells, int rowNum) { this.cols = cols; this.cells = cells; this.rowNum = rowNum; }
        private Object v(String n) { Integer i = cols.get(n); return i == null || i >= cells.length ? null : cells[i]; }
        double d(String n) {
            Object o = v(n);
            if (o instanceof Double x) return x;
            if (o instanceof String s) { try { return Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return 0; } }
            return 0;
        }
        long l(String n) { return (long) d(n); }
        /** Money: 2 decimals, half away from zero (the same rounding PostgreSQL applies), so file totals and database totals compare exactly. */
        BigDecimal m(String n) { return dec(n, 2); }
        /** Quantities: 3 decimals. */
        BigDecimal q(String n) { return dec(n, 3); }
        private BigDecimal dec(String n, int scale) { double v = d(n); if (Double.isNaN(v) || Double.isInfinite(v)) throw new IllegalArgumentException(n + " is not a number"); return BigDecimal.valueOf(v).setScale(scale, java.math.RoundingMode.HALF_UP); }
        boolean has(String n) { Object o = v(n); return o != null && !(o instanceof String s && (s.isBlank() || s.equals("NULL"))); }
        /** Builds a record from a JSON object (live POS sync): numbers become Double, everything else a string. */
        public static Rec ofMap(Map<String, Object> m, int rowNum) {
            Map<String, Integer> cols = new HashMap<>(); Object[] cells = new Object[m.size()]; int i = 0;
            for (var e : m.entrySet()) { cols.put(e.getKey(), i); cells[i++] = e.getValue() instanceof Number n ? (Object) n.doubleValue() : e.getValue() == null ? null : String.valueOf(e.getValue()); }
            return new Rec(cols, cells, rowNum);
        }
        String s(String n) {
            Object o = v(n); String t;
            if (o instanceof String x) t = x.trim(); else if (o instanceof Double x) t = BigDecimal.valueOf(x).stripTrailingZeros().toPlainString(); else t = "";
            return t.equals("NULL") ? "" : t;
        }
        String name(String n, String fallback) { String v = s(n); return v.isEmpty() ? fallback : v; }
        LocalDateTime dt(String n) {
            Object o = v(n);
            if (o instanceof Double x) {
                // Excel serial (days since 1899-12-30). Rounded to the nearest millisecond: that removes binary floating-point error
                // without moving a 19:59:59.997 order into the next hour (the POS stores sub-second times).
                if (x < 1 || x > 2_958_465) return null;
                return LocalDateTime.of(1899, 12, 30, 0, 0).plusNanos(Math.round(x * 86_400_000.0) * 1_000_000L);
            }
            if (o instanceof String x) { try { return LocalDateTime.parse(x.trim().replace(' ', 'T')); } catch (Exception e) { return null; } }
            return null;
        }
    }

    public interface Listener {
        /** Called once per wanted sheet with its header; throw to reject the sheet. */
        void header(String sheetKey, Map<String, Integer> cols);
        void row(String sheetKey, Rec rec);
    }

    /** Lower-case sheet name without the optional "TH_" prefix, so TH_TblSaleOrderHeader and TblSaleOrderHeader both match. */
    static String norm(String sheetName) { String n = sheetName.trim().toLowerCase(Locale.ROOT); return n.startsWith("th_") ? n.substring(3) : n; }

    /** Names of the worksheets in the file (workbook order). */
    static List<String> sheetNames(Path file) throws Exception {
        try (OPCPackage pkg = OPCPackage.open(file.toFile(), org.apache.poi.openxml4j.opc.PackageAccess.READ)) {
            XSSFReader.SheetIterator it = (XSSFReader.SheetIterator) new XSSFReader(pkg).getSheetsData();
            List<String> names = new ArrayList<>(); while (it.hasNext()) { try (InputStream in = it.next()) { names.add(it.getSheetName()); } }
            return names;
        }
    }

    /** Streams one worksheet (matched by normalised name) from the file; returns false when the sheet does not exist. */
    static boolean scanSheet(Path file, String key, Set<String> wantedCols, Listener l) throws Exception {
        try (OPCPackage pkg = OPCPackage.open(file.toFile(), org.apache.poi.openxml4j.opc.PackageAccess.READ)) {
            XSSFReader reader = new XSSFReader(pkg);
            ReadOnlySharedStringsTable sst = new ReadOnlySharedStringsTable(pkg);
            SAXParserFactory f = SAXParserFactory.newInstance(); f.setNamespaceAware(true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);          // no DTDs / external entities in uploaded files
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            XSSFReader.SheetIterator it = (XSSFReader.SheetIterator) reader.getSheetsData();
            while (it.hasNext()) {
                try (InputStream in = it.next()) {
                    if (!norm(it.getSheetName()).equals(norm(key))) continue;
                    f.newSAXParser().parse(new InputSource(in), new SheetHandler(key, wantedCols, sst, l));
                    return true;
                }
            }
        }
        return false;
    }

    private static final class SheetHandler extends DefaultHandler {
        private final String key; private final Set<String> wantedNames; private final ReadOnlySharedStringsTable sst; private final Listener l;
        private Map<String, Integer> cols; private boolean[] keep; private Object[] cells; private int rowNum, col, maxCol; private String type; private final StringBuilder text = new StringBuilder(); private boolean capture;
        private final Map<Integer, String> headerNames = new HashMap<>();

        SheetHandler(String key, Set<String> wantedNames, ReadOnlySharedStringsTable sst, Listener l) { this.key = key; this.wantedNames = wantedNames; this.sst = sst; this.l = l; }

        @Override public void startElement(String uri, String local, String qName, Attributes a) {
            switch (local) {
                case "row" -> { rowNum = Integer.parseInt(a.getValue("r")); cells = cols == null ? null : new Object[maxCol + 1]; }
                case "c" -> { col = colIndex(a.getValue("r")); type = a.getValue("t"); text.setLength(0); }
                case "v", "t" -> { capture = true; text.setLength(0); }
                default -> { }
            }
        }
        @Override public void characters(char[] ch, int s, int len) { if (capture) text.append(ch, s, len); }
        @Override public void endElement(String uri, String local, String qName) {
            switch (local) {
                case "v", "t" -> capture = false;
                case "c" -> {
                    if (cols == null) { Object val = value(); if (val instanceof String s) headerNames.put(col, s.trim()); }   // header row: every cell is a name
                    else if (col < keep.length && keep[col]) cells[col] = value();
                }
                case "row" -> {
                    if (cols == null) {
                        cols = new HashMap<>(); for (var e : headerNames.entrySet()) cols.put(e.getValue(), e.getKey());
                        maxCol = headerNames.keySet().stream().max(Integer::compare).orElse(0); keep = new boolean[maxCol + 1];
                        for (String n : wantedNames) { Integer i = cols.get(n); if (i != null) keep[i] = true; }
                        l.header(key, cols);
                    } else if (cells != null) l.row(key, new Rec(cols, cells, rowNum));
                }
                default -> { }
            }
        }
        private Object value() {
            String t = text.toString();
            if (t.isEmpty()) return null;
            try {
                if ("s".equals(type)) return sst.getItemAt(Integer.parseInt(t.trim())).getString();
                if ("str".equals(type) || "inlineStr".equals(type)) return t;
                if ("b".equals(type)) return "1".equals(t.trim()) ? 1.0 : 0.0;
                if ("e".equals(type)) return null;
                return Double.parseDouble(t.trim());
            } catch (RuntimeException e) { return t; }
        }
        private static int colIndex(String ref) { int n = 0; for (int i = 0; i < ref.length(); i++) { char c = ref.charAt(i); if (c < 'A') break; n = n * 26 + (c - 'A' + 1); } return n - 1; }
    }
}
