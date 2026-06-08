module com.example.lab8 {
    requires javafx.controls;
    requires javafx.fxml;
    requires java.desktop;
    requires com.google.gson;

    opens com.example.lab8   to javafx.fxml;
    opens com.lab8.ui        to javafx.fxml;
    opens com.lab8.models    to com.google.gson;

    exports com.example.lab8;
    exports com.lab8.ui;
    exports com.lab8.models;
    exports com.lab8.network;
    exports com.lab8.conference;
}
