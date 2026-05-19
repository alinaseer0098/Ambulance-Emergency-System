public class Ambulance {
    int id;
    double lat, lon;
    boolean available;

    public Ambulance(int id, double lat, double lon) {
        this.id = id; this.lat = lat; this.lon = lon;
        this.available = true;
    }

    public double distanceTo(double pLat, double pLon) {
        double dLat = this.lat - pLat, dLon = this.lon - pLon;
        return Math.sqrt(dLat * dLat + dLon * dLon);
    }

    public double distanceKm(double pLat, double pLon) {
        final int R = 6371;
        double dLat = Math.toRadians(pLat - this.lat);
        double dLon = Math.toRadians(pLon - this.lon);
        double a = Math.sin(dLat/2)*Math.sin(dLat/2)
                 + Math.cos(Math.toRadians(this.lat))
                 * Math.cos(Math.toRadians(pLat))
                 * Math.sin(dLon/2)*Math.sin(dLon/2);
        return R * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1-a));
    }

    @Override public String toString() { return "AMB-" + id; }
}
