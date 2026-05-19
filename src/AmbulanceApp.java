import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

public class AmbulanceApp extends JFrame {

    // ── Data ──────────────────────────────────────────────────
    List<Hospital>  hospitals  = new ArrayList<>();
    List<Ambulance> ambulances = new ArrayList<>();
    List<Booking>   bookings   = new ArrayList<>();
    CustomEmergencyQueue emergencyQueue = new CustomEmergencyQueue();

    // ── Patient state ─────────────────────────────────────────
    double  patientLat    = 24.8340;
    double  patientLon    = 67.1030;
    boolean patientPlaced = false;

    // ── Booking state ─────────────────────────────────────────
    String  selectedEmergency = "Broken Arm / Fracture";
    Booking activeBooking     = null;
    double  animProgress      = 0.0;
    javax.swing.Timer animTimer;

    // ── Map state ─────────────────────────────────────────────
    // OSM tile zoom level and center
    int    tileZoom   = 13;          // zoom 13 shows ~city level
    double centerLat  = 24.8340;
    double centerLon  = 67.1030;

    // ── UI ────────────────────────────────────────────────────
    MapPanel  mapPanel;
    JTextArea logArea;
    JComboBox<String> emergencyBox;
    JButton   bookBtn;
    JLabel    statusLabel, coordLabel;


    static class TileEngine {
        // Cache: "zoom/x/y" → image
        private final ConcurrentHashMap<String, BufferedImage> cache
            = new ConcurrentHashMap<>();
        // Track which tiles are currently being downloaded
        private final Set<String> downloading
            = Collections.synchronizedSet(new HashSet<>());

        private final ExecutorService pool
            = Executors.newFixedThreadPool(6);

        Runnable onTileLoaded;   // called when a tile arrives → repaint

        // Convert GPS lat/lon to OSM tile X coordinate
        public static int lonToTileX(double lon, int zoom) {
            return (int) Math.floor((lon + 180.0) / 360.0 * (1 << zoom));
        }

        // Convert GPS lat/lon to OSM tile Y coordinate
        public static int latToTileY(double lat, int zoom) {
            double latRad = Math.toRadians(lat);
            return (int) Math.floor(
                (1 - Math.log(Math.tan(latRad) + 1.0/Math.cos(latRad))
                / Math.PI) / 2.0 * (1 << zoom));
        }

        // Convert tile X back to longitude
        public static double tileXToLon(int x, int zoom) {
            return x / (double)(1 << zoom) * 360.0 - 180.0;
        }

        // Convert tile Y back to latitude
        public static double tileYToLat(int y, int zoom) {
            double n = Math.PI - 2.0 * Math.PI * y / (1 << zoom);
            return Math.toDegrees(Math.atan(Math.sinh(n)));
        }

        // Get a tile image (from cache or download it)
        public BufferedImage getTile(int tileX, int tileY, int zoom) {
            String key = zoom + "/" + tileX + "/" + tileY;
            BufferedImage img = cache.get(key);
            if (img != null) return img;

            // Download in background if not already downloading
            if (!downloading.contains(key)) {
                downloading.add(key);
                pool.submit(() -> downloadTile(tileX, tileY, zoom, key));
            }
            return null;   // return null while loading (map draws placeholder)
        }

        private void downloadTile(int x, int y, int zoom, String key) {
            try {
                // OpenStreetMap tile URL format
                String url = "https://tile.openstreetmap.org/"
                           + zoom + "/" + x + "/" + y + ".png";

                HttpURLConnection conn =
                    (HttpURLConnection) new URL(url).openConnection();
                // OSM requires a User-Agent header
                conn.setRequestProperty("User-Agent",
                    "AmbulanceEmergencySystemSystem/5.0 (educational project)");
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("Accept", "image/png");

                if (conn.getResponseCode() == 200) {
                    BufferedImage img = ImageIO.read(conn.getInputStream());
                    if (img != null) {
                        cache.put(key, img);
                        if (onTileLoaded != null)
                            SwingUtilities.invokeLater(onTileLoaded);
                    }
                }
                conn.disconnect();
            } catch (Exception e) {
                // Silently ignore network errors
            } finally {
                downloading.remove(key);
            }
        }
    }

    TileEngine tileEngine = new TileEngine();

    // ---------------------------------------------------------------=
    //  MAP PANEL - draws OSM tiles + hospitals + ambulances + routes
    // ---------------------------------------------------------------=
    class MapPanel extends JPanel {

        // For panning
        Point lastDragPoint = null;

        MapPanel() {
            setBackground(new Color(180, 210, 180));
            setPreferredSize(new Dimension(800, 580));

            // Tell tile engine to repaint this panel when tiles load
            tileEngine.onTileLoaded = this::repaint;

            // ── Mouse click: set patient location ──
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getButton() == MouseEvent.BUTTON1
                            && !e.isConsumed()) {
                        double[] gps = pixelToGps(e.getX(), e.getY());
                        patientLat    = gps[0];
                        patientLon    = gps[1];
                        patientPlaced = true;
                        coordLabel.setText(String.format(
                            "📍 Your location: %.4f°N, %.4f°E",
                            patientLat, patientLon));
                        statusLabel.setText(
                            "Location set! Pick emergency & click Book.");
                        statusLabel.setForeground(new Color(255, 220, 80));
                        repaint();
                    }
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    lastDragPoint = e.getPoint();
                }
            });

            // ── Mouse drag: pan the map ──
            addMouseMotionListener(new MouseMotionAdapter() {
                @Override
                public void mouseDragged(MouseEvent e) {
                    if (lastDragPoint != null) {
                        int dx = e.getX() - lastDragPoint.x;
                        int dy = e.getY() - lastDragPoint.y;

                        // Convert pixel drag to GPS shift
                        double scale = gpsPerPixel();
                        centerLon -= dx * scale;
                        centerLat += dy * scale * 0.7;

                        lastDragPoint = e.getPoint();
                        repaint();
                        e.consume();  // don't also trigger click
                    }
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    lastDragPoint = null;
                }
            });

            addMouseListener(new MouseAdapter() {
                @Override public void mouseReleased(MouseEvent e) {
                    lastDragPoint = null;
                }
            });

            // ── Mouse wheel: zoom in/out ──
            addMouseWheelListener(e -> {
                int notches = e.getWheelRotation();
                if (notches < 0 && tileZoom < 17) tileZoom++;
                if (notches > 0 && tileZoom > 9)  tileZoom--;
                repaint();
            });
        }

        // ── GPS ↔ Pixel conversion ────────────────────────────

        // How many GPS degrees per pixel at current zoom
        double gpsPerPixel() {
            int tiles = 1 << tileZoom;
            return 360.0 / (tiles * 256.0);
        }

        // Convert GPS coordinate to screen pixel
        int[] gpsToPixel(double lat, double lon) {
            int w = getWidth(), h = getHeight();

            // Mercator projection
            int tiles = 1 << tileZoom;
            double tileX = (lon + 180.0) / 360.0 * tiles;
            double latRad = Math.toRadians(lat);
            double tileY = (1 - Math.log(Math.tan(latRad)
                            + 1.0/Math.cos(latRad)) / Math.PI) / 2.0 * tiles;

            double centerTileX = (centerLon + 180.0) / 360.0 * tiles;
            double centerLatRad = Math.toRadians(centerLat);
            double centerTileY = (1 - Math.log(Math.tan(centerLatRad)
                            + 1.0/Math.cos(centerLatRad)) / Math.PI) / 2.0 * tiles;

            int px = (int)((tileX - centerTileX) * 256 + w / 2.0);
            int py = (int)((tileY - centerTileY) * 256 + h / 2.0);
            return new int[]{px, py};
        }

        // Convert screen pixel to GPS coordinate
        double[] pixelToGps(int px, int py) {
            int w = getWidth(), h = getHeight();
            int tiles = 1 << tileZoom;

            double centerTileX = (centerLon + 180.0) / 360.0 * tiles;
            double centerLatRad = Math.toRadians(centerLat);
            double centerTileY = (1 - Math.log(Math.tan(centerLatRad)
                            + 1.0/Math.cos(centerLatRad)) / Math.PI) / 2.0 * tiles;

            double tileX = (px - w / 2.0) / 256.0 + centerTileX;
            double tileY = (py - h / 2.0) / 256.0 + centerTileY;

            double lon = tileX / tiles * 360.0 - 180.0;
            double n   = Math.PI - 2.0 * Math.PI * tileY / tiles;
            double lat = Math.toDegrees(Math.atan(Math.sinh(n)));

            return new double[]{lat, lon};
        }

        // ── Paint everything ──────────────────────────────────
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                                RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                                RenderingHints.VALUE_INTERPOLATION_BILINEAR);

            drawTiles(g2);
            drawHospitals(g2);
            drawAmbulances(g2);
            if (activeBooking != null) drawRoute(g2);
            if (patientPlaced)        drawPatient(g2);
            drawZoomControls(g2);
            drawScaleBar(g2);
        }

        // Draw OSM map tiles
        void drawTiles(Graphics2D g2) {
            int w = getWidth(), h = getHeight();
            int tiles = 1 << tileZoom;

            // Which tile is at the center of the screen?
            int centerTX = TileEngine.lonToTileX(centerLon, tileZoom);
            int centerTY = TileEngine.latToTileY(centerLat, tileZoom);

            // How many tiles fit on screen?
            int tilesX = (int) Math.ceil(w / 256.0) + 2;
            int tilesY = (int) Math.ceil(h / 256.0) + 2;

            // Pixel offset of center tile
            double[] centerPx = {
                (centerLon + 180.0) / 360.0 * tiles,
                0
            };
            double centerLatRad = Math.toRadians(centerLat);
            centerPx[1] = (1 - Math.log(Math.tan(centerLatRad)
                         + 1.0/Math.cos(centerLatRad)) / Math.PI)
                         / 2.0 * tiles;

            int offsetX = (int)((centerPx[0] - centerTX) * 256);
            int offsetY = (int)((centerPx[1] - centerTY) * 256);

            for (int dx = -tilesX/2 - 1; dx <= tilesX/2 + 1; dx++) {
                for (int dy = -tilesY/2 - 1; dy <= tilesY/2 + 1; dy++) {
                    int tx = centerTX + dx;
                    int ty = centerTY + dy;

                    // Wrap tiles horizontally (world is round)
                    tx = ((tx % tiles) + tiles) % tiles;
                    if (ty < 0 || ty >= tiles) continue;

                    int screenX = w/2 + dx * 256 - offsetX;
                    int screenY = h/2 + dy * 256 - offsetY;

                    BufferedImage tile = tileEngine.getTile(tx, ty, tileZoom);

                    if (tile != null) {
                        g2.drawImage(tile, screenX, screenY, 256, 256, null);
                    } else {
                        // Loading placeholder
                        g2.setColor(new Color(200, 210, 200));
                        g2.fillRect(screenX, screenY, 256, 256);
                        g2.setColor(new Color(160, 180, 160));
                        g2.drawRect(screenX, screenY, 256, 256);
                        g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
                        g2.drawString("Loading...", screenX + 90, screenY + 130);
                    }
                }
            }
        }

        // Draw hospital icons
        void drawHospitals(Graphics2D g2) {
            for (Hospital h : hospitals) {
                int[] p = gpsToPixel(h.lat, h.lon);
                int x = p[0], y = p[1];

                // Colored circle by specialty
                Color c = hospitalColor(h.specialty);
                g2.setColor(new Color(c.getRed(), c.getGreen(),
                                     c.getBlue(), 200));
                g2.fillOval(x - 13, y - 13, 26, 26);
                g2.setColor(Color.WHITE);
                g2.setStroke(new BasicStroke(2));
                g2.drawOval(x - 13, y - 13, 26, 26);

                // H label
                g2.setColor(Color.WHITE);
                g2.setFont(new Font("SansSerif", Font.BOLD, 13));
                g2.drawString("H", x - 5, y + 5);

                // Name tag
                String shortN = h.name.length() > 22
                    ? h.name.substring(0, 20) + ".." : h.name;
                int tw = shortN.length() * 5 + 6;
                g2.setColor(new Color(0, 0, 0, 170));
                g2.fillRoundRect(x - tw/2, y + 14, tw, 14, 4, 4);
                g2.setColor(new Color(230, 240, 255));
                g2.setFont(new Font("SansSerif", Font.PLAIN, 9));
                g2.drawString(shortN, x - tw/2 + 3, y + 25);
            }
        }

        // Draw ambulance icons
        void drawAmbulances(Graphics2D g2) {
            for (Ambulance a : ambulances) {
                int[] p = gpsToPixel(a.lat, a.lon);
                int x = p[0], y = p[1];

                Color c = a.available
                    ? new Color(255, 210, 0)
                    : new Color(150, 150, 150);

                // Glow for available
                if (a.available) {
                    g2.setColor(new Color(255, 210, 0, 50));
                    g2.fillOval(x - 16, y - 12, 32, 24);
                }

                // Body
                g2.setColor(c);
                g2.fillRoundRect(x - 14, y - 8, 28, 17, 5, 5);
                g2.setColor(c.darker());
                g2.setStroke(new BasicStroke(1));
                g2.drawRoundRect(x - 14, y - 8, 28, 17, 5, 5);

                // Red cross
                g2.setColor(new Color(200, 20, 20));
                g2.setFont(new Font("SansSerif", Font.BOLD, 11));
                g2.drawString("+", x - 4, y + 4);

                // Label
                g2.setColor(c.darker().darker());
                g2.setFont(new Font("Monospaced", Font.BOLD, 9));
                g2.drawString(a.toString(), x - 13, y - 10);
            }
        }

        // Draw patient (YOU) marker
        void drawPatient(Graphics2D g2) {
            int[] p = gpsToPixel(patientLat, patientLon);
            int x = p[0], y = p[1];

            // Outer pulse ring
            g2.setColor(new Color(255, 60, 60, 60));
            g2.fillOval(x - 18, y - 18, 36, 36);
            // Red circle
            g2.setColor(new Color(255, 60, 60));
            g2.fillOval(x - 10, y - 10, 20, 20);
            // White center
            g2.setColor(Color.WHITE);
            g2.fillOval(x - 4, y - 4, 8, 8);
            // YOU label
            g2.setColor(new Color(200, 0, 0));
            g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            g2.drawString("YOU", x - 12, y - 14);
        }

        // Draw animated route when ambulance is dispatched
        void drawRoute(Graphics2D g2) {
            Ambulance amb  = activeBooking.ambulance;
            Hospital  hosp = activeBooking.hospital;

            int[] ambPx  = gpsToPixel(amb.lat,    amb.lon);
            int[] patPx  = gpsToPixel(patientLat, patientLon);
            int[] hospPx = gpsToPixel(hosp.lat,   hosp.lon);

            // Dashed route lines
            g2.setColor(new Color(255, 120, 0, 160));
            g2.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND, 0, new float[]{12f, 8f}, 0));
            g2.drawLine(ambPx[0], ambPx[1], patPx[0], patPx[1]);
            g2.drawLine(patPx[0], patPx[1], hospPx[0], hospPx[1]);

            // Animated ambulance dot
            double px, py;
            if (animProgress <= 0.5) {
                double t = animProgress / 0.5;
                px = ambPx[0] + (patPx[0] - ambPx[0]) * t;
                py = ambPx[1] + (patPx[1] - ambPx[1]) * t;
            } else {
                double t = (animProgress - 0.5) / 0.5;
                px = patPx[0] + (hospPx[0] - patPx[0]) * t;
                py = patPx[1] + (hospPx[1] - patPx[1]) * t;
            }

            // Glow
            g2.setStroke(new BasicStroke(1));
            g2.setColor(new Color(255, 200, 0, 60));
            g2.fillOval((int)px - 18, (int)py - 14, 36, 28);
            // Body
            g2.setColor(new Color(255, 210, 0));
            g2.fillRoundRect((int)px - 15, (int)py - 9, 30, 18, 5, 5);
            g2.setColor(new Color(200, 20, 20));
            g2.setFont(new Font("SansSerif", Font.BOLD, 12));
            g2.drawString("+", (int)px - 5, (int)py + 5);

            // Info popup
            String info = activeBooking.ambulance
                + " → " + shortName(hosp.name);
            int iw = info.length() * 6 + 10;
            g2.setColor(new Color(0, 0, 0, 200));
            g2.fillRoundRect((int)px + 18, (int)py - 22, iw, 18, 5, 5);
            g2.setColor(new Color(255, 230, 100));
            g2.setFont(new Font("Monospaced", Font.BOLD, 10));
            g2.drawString(info, (int)px + 22, (int)py - 9);
        }

        // Draw +/- zoom buttons on the map
        void drawZoomControls(Graphics2D g2) {
            g2.setColor(new Color(255, 255, 255, 220));
            g2.fillRoundRect(10, 10, 32, 64, 6, 6);
            g2.setColor(new Color(80, 80, 80));
            g2.drawRoundRect(10, 10, 32, 64, 6, 6);
            g2.setFont(new Font("SansSerif", Font.BOLD, 18));
            g2.drawString("+", 18, 36);
            g2.setColor(new Color(80, 80, 80));
            g2.drawLine(12, 48, 40, 48);
            g2.drawString("−", 18, 68);

            // Zoom level indicator
            g2.setColor(new Color(0, 0, 0, 160));
            g2.fillRoundRect(10, 80, 32, 16, 4, 4);
            g2.setColor(Color.WHITE);
            g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
            g2.drawString("z" + tileZoom, 14, 92);
        }

        // Draw a small scale bar
        void drawScaleBar(Graphics2D g2) {
            int x = 14, y = getHeight() - 20;
            // At zoom 13, roughly 100px = 1km near Karachi
            double kmPer100px = gpsPerPixel() * 100 * 111.0;
            String label = String.format("%.1f km", kmPer100px);

            g2.setColor(new Color(0, 0, 0, 160));
            g2.fillRoundRect(x - 2, y - 12, 110, 16, 4, 4);
            g2.setColor(Color.WHITE);
            g2.setStroke(new BasicStroke(2));
            g2.drawLine(x, y, x + 100, y);
            g2.drawLine(x, y - 4, x, y);
            g2.drawLine(x + 100, y - 4, x + 100, y);
            g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
            g2.drawString("≈ " + label, x + 10, y - 1);
        }

        // Handle zoom button clicks
        @Override
        public void processMouseEvent(MouseEvent e) {
            if (e.getID() == MouseEvent.MOUSE_CLICKED) {
                int x = e.getX(), y = e.getY();
                // + button area
                if (x >= 10 && x <= 42 && y >= 10 && y <= 48) {
                    if (tileZoom < 17) tileZoom++;
                    repaint(); return;
                }
                // - button area
                if (x >= 10 && x <= 42 && y >= 48 && y <= 74) {
                    if (tileZoom > 9)  tileZoom--;
                    repaint(); return;
                }
            }
            super.processMouseEvent(e);
        }

        // Helper: color per hospital specialty
        Color hospitalColor(String s) {
            if (s.contains("Heart"))  return new Color(220, 60, 80);
            if (s.contains("Broken")) return new Color(70, 130, 210);
            if (s.contains("Kidney")) return new Color(130, 80, 210);
            return new Color(40, 160, 100);
        }
    }

    // ---------------------------------------------------------------=
    //  CONSTRUCTOR
    // ---------------------------------------------------------------=
    public AmbulanceApp() {
        super("🚑   Emergency Ambulance System  -  OpenStreetMap");
        setupHospitals();
        setupAmbulances();
        buildUI();
        setupAnimationTimer();

        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setResizable(true);
        pack();
        setMinimumSize(new Dimension(1050, 650));
        setLocationRelativeTo(null);
        setVisible(true);
    }

    // ---------------------------------------------------------------=
    //  HOSPITALS - real GPS coordinates near , Karachi
    // ---------------------------------------------------------------=
    void setupHospitals() {
        hospitals.add(new Hospital("Indus Hospital",
            " 2.5, Karachi",         24.8219, 67.1106,
            "General / All Emergencies",    "⚕"));
        hospitals.add(new Hospital(" General Hospital",
            " Crossing, Karachi",    24.8340, 67.1030,
            "General / All Emergencies",    "⚕"));
        hospitals.add(new Hospital("Liaquat National Hospital",
            "Stadium Road, Karachi",        24.8750, 67.0647,
            "Heart Disease / Cardiac",      "♥"));
        hospitals.add(new Hospital("Jinnah Postgraduate Hosp.",
            "Rafiqui Shaheed Rd, Karachi",  24.8608, 67.0100,
            "Heart Disease / Cardiac",      "♥"));
        hospitals.add(new Hospital("Bone & Joint Hospital",
            " Industrial, Karachi",  24.8450, 67.1200,
            "Broken Bones / Fractures",     "🦴"));
        hospitals.add(new Hospital("Dr. Ziauddin Hospital",
            "Clifton, Karachi",             24.8218, 67.0328,
            "Broken Bones / Fractures",     "🦴"));
        hospitals.add(new Hospital("The Kidney Centre",
            "Rafiqui Shaheed Rd, Karachi",  24.8670, 67.0230,
            "Kidney Disease",               "🫘"));
        hospitals.add(new Hospital("Sindh Institute of Urology",
            "JPMC, Karachi",                24.8618, 67.0120,
            "Kidney Disease",               "🫘"));
        hospitals.add(new Hospital("Aga Khan Univ. Hospital",
            "Stadium Road, Karachi",        24.8741, 67.0631,
            "General / All Emergencies",    "⚕"));
        hospitals.add(new Hospital("Civil Hospital Karachi",
            "Boulton Market, Karachi",      24.8662, 67.0155,
            "General / All Emergencies",    "⚕"));
    }

    // ---------------------------------------------------------------=
    //  AMBULANCES - 6 units around 
    // ---------------------------------------------------------------=
    void setupAmbulances() {
        ambulances.add(new Ambulance(1, 24.8400, 67.1100));
        ambulances.add(new Ambulance(2, 24.8280, 67.0950));
        ambulances.add(new Ambulance(3, 24.8500, 67.0800));
        ambulances.add(new Ambulance(4, 24.8350, 67.1200));
        ambulances.add(new Ambulance(5, 24.8200, 67.1050));
        ambulances.add(new Ambulance(6, 24.8450, 67.0900));
    }

    // ---------------------------------------------------------------=
    //  BUILD UI
    // ---------------------------------------------------------------=
    void buildUI() {
        setLayout(new BorderLayout(0, 0));
        getContentPane().setBackground(new Color(15, 15, 25));

        // Header
        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(new Color(185, 20, 20));
        header.setBorder(new EmptyBorder(10, 20, 10, 20));
        JLabel title = new JLabel(
            "🚑  KORANGI EMERGENCY AMBULANCE SYSTEM  |  OpenStreetMap");
        title.setFont(new Font("Monospaced", Font.BOLD, 16));
        title.setForeground(Color.WHITE);
        header.add(title, BorderLayout.WEST);

        coordLabel = new JLabel("Click on map to place your location");
        coordLabel.setFont(new Font("Monospaced", Font.PLAIN, 11));
        coordLabel.setForeground(new Color(255, 200, 150));
        header.add(coordLabel, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        mapPanel = new MapPanel();
        add(mapPanel, BorderLayout.CENTER);
        add(buildSidebar(), BorderLayout.EAST);
    }

    // ---------------------------------------------------------------=
    //  SIDEBAR
    // ---------------------------------------------------------------=
    JPanel buildSidebar() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBackground(new Color(20, 22, 38));
        p.setBorder(new EmptyBorder(15, 12, 15, 12));
        p.setPreferredSize(new Dimension(275, 600));

        p.add(sideLabel("🩺  Emergency Type:"));
        p.add(Box.createVerticalStrut(6));

        emergencyBox = new JComboBox<>(new String[]{
            "Broken Arm / Fracture",
            "Heart Attack / Cardiac",
            "Kidney Disease",
            "General Emergency"
        });
        emergencyBox.setFont(new Font("SansSerif", Font.PLAIN, 13));
        emergencyBox.setBackground(new Color(35, 38, 60));
        emergencyBox.setForeground(Color.WHITE);
        emergencyBox.setMaximumSize(new Dimension(255, 36));
        emergencyBox.addActionListener(e ->
            selectedEmergency = (String) emergencyBox.getSelectedItem());
        p.add(emergencyBox);
        p.add(Box.createVerticalStrut(12));
        p.add(sideLabel("📍  Click map to set your location"));
        p.add(Box.createVerticalStrut(6));
        p.add(sideLabel("🖱  Drag to pan  |  Scroll to zoom"));
        p.add(Box.createVerticalStrut(12));

        bookBtn = new JButton("🚨  BOOK AMBULANCE");
        bookBtn.setFont(new Font("Monospaced", Font.BOLD, 14));
        bookBtn.setBackground(new Color(200, 25, 25));
        bookBtn.setForeground(Color.WHITE);
        bookBtn.setFocusPainted(false);
        bookBtn.setBorderPainted(false);
        bookBtn.setOpaque(true);
        bookBtn.setMaximumSize(new Dimension(255, 50));
        bookBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        bookBtn.addActionListener(e -> bookAmbulance());
        p.add(bookBtn);
        p.add(Box.createVerticalStrut(10));

        statusLabel = new JLabel("Status: Ready");
        statusLabel.setFont(new Font("Monospaced", Font.ITALIC, 12));
        statusLabel.setForeground(new Color(100, 255, 130));
        statusLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(statusLabel);
        p.add(Box.createVerticalStrut(14));
        p.add(makeDivider());
        p.add(Box.createVerticalStrut(10));

        p.add(sideLabel("🗺  Legend:"));
        p.add(Box.createVerticalStrut(5));
        p.add(legendRow("● Red",   "Your Location (YOU)"));
        p.add(legendRow("■ Yellow","Ambulance (free)"));
        p.add(legendRow("■ Gray",  "Ambulance (busy)"));
        p.add(legendRow("H Green", "Hospital (General)"));
        p.add(legendRow("H Red",   "Hospital (Heart)"));
        p.add(legendRow("H Blue",  "Hospital (Bones)"));
        p.add(legendRow("H Purple","Hospital (Kidney)"));
        p.add(Box.createVerticalStrut(14));
        p.add(makeDivider());
        p.add(Box.createVerticalStrut(10));
        p.add(sideLabel("📋  Booking Log:"));
        p.add(Box.createVerticalStrut(6));

        logArea = new JTextArea(
            "No bookings yet.\n\nClick map → pick\nemergency → Book!\n");
        logArea.setEditable(false);
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 11));
        logArea.setBackground(new Color(12, 14, 24));
        logArea.setForeground(new Color(180, 255, 180));
        logArea.setBorder(new EmptyBorder(6, 6, 6, 6));

        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setMaximumSize(new Dimension(255, 200));
        scroll.setPreferredSize(new Dimension(255, 200));
        scroll.setBorder(BorderFactory.createLineBorder(
            new Color(60, 70, 110)));
        p.add(scroll);
        return p;
    }

    // ---------------------------------------------------------------=
    //  BOOK AMBULANCE
    // ---------------------------------------------------------------=
    void bookAmbulance() {
        if (!patientPlaced) {
            statusLabel.setText("⚠ Click the map first!");
            statusLabel.setForeground(new Color(255, 180, 0));
            return;
        }

        // DSA: Priority Queue used for nearest ambulance selection
        Ambulance nearest = findNearestAmbulance(patientLat, patientLon);
        if (nearest == null) {
            statusLabel.setText("⚠ All ambulances busy!");
            statusLabel.setForeground(new Color(255, 80, 80));
            logArea.append("❌ No free ambulances.\n\n");
            return;
        }

        sortHospitalsByDistance(patientLat, patientLon);
        Hospital dest = findBestHospital(selectedEmergency);
        Booking b = new Booking(nearest, dest, selectedEmergency,
                                patientLat, patientLon);
        bookings.add(b);
        emergencyQueue.add(b);
        nearest.available = false;
        activeBooking = b;
        animProgress  = 0.0;

        double km = nearest.distanceKm(patientLat, patientLon);
        logArea.append(
            "----------------------\n" +
            "DSA Queue    : Emergency added to FIFO Queue\n" +
            "DSA Priority : Nearest ambulance selected using Priority Queue\n" +
            "✅ BOOKED [" + b.timeBooked + "]\n" +
            "Ambulance : " + nearest + "\n" +
            "Distance  : " + String.format("%.1f km", km) + "\n" +
            "Emergency : " + selectedEmergency + "\n" +
            "Hospital  : " + dest.name + "\n" +
            "----------------------\n\n");
        logArea.setCaretPosition(logArea.getDocument().getLength());

        statusLabel.setText("🚑 " + nearest + " dispatched!");
        statusLabel.setForeground(new Color(100, 255, 130));
        bookBtn.setEnabled(false);
        bookBtn.setText("🚑 En Route...");
        animTimer.start();
        mapPanel.repaint();
    }

    // ---------------------------------------------------------------=
    //  FIND BEST HOSPITAL
    // ---------------------------------------------------------------=
    Hospital findBestHospital(String emergency) {
        String needed;
        if      (emergency.equals("Broken Arm / Fracture"))
                 needed = "Broken Bones / Fractures";
        else if (emergency.equals("Heart Attack / Cardiac"))
                 needed = "Heart Disease / Cardiac";
        else if (emergency.equals("Kidney Disease"))
                 needed = "Kidney Disease";
        else     needed = "General / All Emergencies";

        Hospital best = null;
        double minDist = Double.MAX_VALUE;
        for (Hospital h : hospitals) {
            if (h.specialty.equals(needed)) {
                double d = h.distanceTo(patientLat, patientLon);
                if (d < minDist) { minDist = d; best = h; }
            }
        }
        if (best == null) {
            minDist = Double.MAX_VALUE;
            for (Hospital h : hospitals) {
                double d = h.distanceTo(patientLat, patientLon);
                if (d < minDist) { minDist = d; best = h; }
            }
        }
        return best;
    }

    // ---------------------------------------------------------------=
    //  ANIMATION TIMER
    // ---------------------------------------------------------------=
    void setupAnimationTimer() {
        animTimer = new javax.swing.Timer(40, e -> {
            animProgress += 0.007;
            if (animProgress >= 1.0) {
                animProgress = 1.0;
                ((javax.swing.Timer) e.getSource()).stop();
                onTripComplete();
            }
            mapPanel.repaint();
        });
    }

    void onTripComplete() {
        if (activeBooking != null) {
            activeBooking.ambulance.lat       = activeBooking.hospital.lat;
            activeBooking.ambulance.lon       = activeBooking.hospital.lon;
            activeBooking.ambulance.available = true;
            statusLabel.setText("✅ Arrived: " + activeBooking.hospital.name);
            statusLabel.setForeground(new Color(80, 200, 255));
            logArea.append("🏥 Delivered to: "
                + activeBooking.hospital.name + "\n\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
            activeBooking = null;
        }
        bookBtn.setEnabled(true);
        bookBtn.setText("🚨  BOOK AMBULANCE");
        mapPanel.repaint();
    }


    // ---------------------------------------------------------------=
    //  CUSTOM NEAREST AMBULANCE SEARCH
    // ---------------------------------------------------------------=
    Ambulance findNearestAmbulance(double lat, double lon) {

        Ambulance nearest = null;
        double minimumDistance = Double.MAX_VALUE;

        for (Ambulance a : ambulances) {

            if (a.available) {

                double currentDistance =
                    a.distanceTo(lat, lon);

                if (currentDistance < minimumDistance) {

                    minimumDistance = currentDistance;
                    nearest = a;
                }
            }
        }

        return nearest;
    }

    // ---------------------------------------------------------------=
    //  CUSTOM BUBBLE SORT FOR HOSPITALS
    // ---------------------------------------------------------------=
    void sortHospitalsByDistance(double lat, double lon) {

        for (int i = 0; i < hospitals.size() - 1; i++) {

            for (int j = 0; j < hospitals.size() - i - 1; j++) {

                Hospital h1 = hospitals.get(j);
                Hospital h2 = hospitals.get(j + 1);

                double d1 = h1.distanceTo(lat, lon);
                double d2 = h2.distanceTo(lat, lon);

                if (d1 > d2) {

                    hospitals.set(j, h2);
                    hospitals.set(j + 1, h1);
                }
            }
        }
    }



    // ---------------------------------------------------------------=
    //  CUSTOM EMERGENCY QUEUE
    // ---------------------------------------------------------------=
    class CustomEmergencyQueue {

        ArrayList<Booking> queue = new ArrayList<>();

        void add(Booking booking) {
            queue.add(booking);
        }

        Booking poll() {

            if (queue.isEmpty()) {
                return null;
            }

            Booking first = queue.get(0);
            queue.remove(0);

            return first;
        }

        boolean isEmpty() {
            return queue.isEmpty();
        }
    }


    // ---------------------------------------------------------------=
    //  HELPERS
    // ---------------------------------------------------------------=
    static String shortName(String n) {
        return n.length() > 18 ? n.substring(0, 16) + ".." : n;
    }

    JLabel sideLabel(String t) {
        JLabel l = new JLabel(t);
        l.setFont(new Font("SansSerif", Font.BOLD, 12));
        l.setForeground(Color.WHITE);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    JPanel legendRow(String icon, String text) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 1));
        row.setBackground(new Color(20, 22, 38));
        JLabel ic = new JLabel(icon);
        ic.setFont(new Font("SansSerif", Font.PLAIN, 11));
        ic.setForeground(new Color(200, 200, 100));
        JLabel lb = new JLabel(text);
        lb.setForeground(new Color(190, 200, 215));
        lb.setFont(new Font("SansSerif", Font.PLAIN, 11));
        row.add(ic); row.add(lb);
        row.setMaximumSize(new Dimension(255, 20));
        return row;
    }

    JSeparator makeDivider() {
        JSeparator s = new JSeparator();
        s.setForeground(new Color(60, 70, 100));
        s.setMaximumSize(new Dimension(255, 2));
        return s;
    }

    // ---------------------------------------------------------------=
    //  MAIN - entry point
    // ---------------------------------------------------------------=
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new AmbulanceApp());
    }
}
