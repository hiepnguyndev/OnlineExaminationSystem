package vn.ltm.exam.admin.ui;

import javafx.application.Application;

/** Điểm vào khi chạy file jar đóng gói (lớp main không được kế thừa Application). */
public final class AdminLauncher {
    private AdminLauncher() { }

    public static void main(String[] args) {
        Application.launch(AdminApp.class, args);
    }
}
