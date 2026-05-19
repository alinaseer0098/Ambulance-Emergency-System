public class Hospital {
    String name, address, specialty, emoji;
    double lat, lon;

    public Hospital(String name, String address, double lat, double lon,
                    String specialty, String emoji) {
        this.name = name; this.address = address;
        this.lat = lat;   this.lon = lon;
        this.specialty = specialty; this.emoji = emoji;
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

    @Override public String toString() { return name; }
}
