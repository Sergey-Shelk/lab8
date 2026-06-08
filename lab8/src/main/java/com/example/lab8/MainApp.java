package com.example.lab8;

import com.lab8.ui.MainController;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

public class MainApp extends Application {

    @Override
    public void start(Stage primaryStage) throws Exception {
        FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/main.fxml"));
        VBox root = loader.load();

        Scene scene = new Scene(root, 900, 680);
        scene.getStylesheets().add(getClass().getResource("/css/style.css").toExternalForm());

        primaryStage.setTitle("Lab8 — Групповой звонок (Конференция)");
        primaryStage.setScene(scene);
        primaryStage.setOnCloseRequest(e -> {
            MainController ctrl = loader.getController();
            ctrl.shutdown();
        });
        primaryStage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
