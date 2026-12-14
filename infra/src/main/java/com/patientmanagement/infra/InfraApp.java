package com.patientmanagement.infra;

import software.amazon.awscdk.App;
import software.amazon.awscdk.AppProps;

public class InfraApp {

    public static void main(String[] args) {
        App app = new App(AppProps.builder()
                .outdir(System.getProperty("cdk.outdir", "cdk.out"))
                .build());
        new PatientManagementStack(app, "patient-management-local");
        app.synth();
    }
}
