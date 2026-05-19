import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public class Booking {
    Ambulance ambulance;
    Hospital  hospital;
    String    emergency, timeBooked;
    double    patientLat, patientLon;

    public Booking(Ambulance ambulance, Hospital hospital,
                   String emergency, double pLat, double pLon) {
        this.ambulance  = ambulance;
        this.hospital   = hospital;
        this.emergency  = emergency;
        this.patientLat = pLat;
        this.patientLon = pLon;
        this.timeBooked = LocalTime.now()
            .format(DateTimeFormatter.ofPattern("hh:mm a"));
    }
}
