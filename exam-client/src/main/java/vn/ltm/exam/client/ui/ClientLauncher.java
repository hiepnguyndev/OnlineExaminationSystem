package vn.ltm.exam.client.ui;

import javafx.application.Application;

/**
 * Điểm vào khi chạy file jar đóng gói (java -jar exam-client.jar).
 * Lớp main KHÔNG được kế thừa Application, nếu không JVM báo "JavaFX runtime components are missing"
 * khi JavaFX nằm trên classpath thay vì module path.
 */
public final class ClientLauncher {
    private ClientLauncher() { }

    public static void main(String[] args) {
        Application.launch(ClientApp.class, args);
    }
}
