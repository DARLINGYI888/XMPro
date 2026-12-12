plugins {
    kotlin("jvm") version "2.0.20"
    application
}

group = "teikengstudio.xmpro"
version = "0.1.24"

kotlin {
    jvmToolchain(17)
}

sourceSets {
    main {
        kotlin {
            srcDir("src/main/kotlin")
            srcDir("../android/app/src/main/kotlin")
            include(
                "teikengstudio/xmpro/desktop/**",
                "teikengstudio/xmpro/api/**",
                "teikengstudio/xmpro/model/**",
                "teikengstudio/xmpro/data/AccountSummary.kt",
                "teikengstudio/xmpro/data/AppStorage.kt",
                "teikengstudio/xmpro/data/Bookmark.kt",
                "teikengstudio/xmpro/data/PlaySession.kt",
                "teikengstudio/xmpro/data/UsageLedger.kt",
            )
        }
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")
}

application {
    mainClass.set("teikengstudio.xmpro.desktop.MainKt")
    applicationDefaultJvmArgs = listOf(
        "-Xms16m",
        "-Xmx96m",
        "-XX:+UseSerialGC",
        "-Dfile.encoding=UTF-8",
    )
}
