buildscript {
    val kotlinVersion = "1.9.24"
    val agpVersion = "8.2.2"
    val takdevVersion = "2.+"

    repositories {
        google()
        mavenCentral()
        mavenLocal()
    }
    dependencies {
        classpath("com.android.tools.build:gradle:$agpVersion")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
        // Provided by your local TAK.gov ATAK-CIV SDK (install into mavenLocal or configure takrepo in local.properties)
        classpath("com.atakmap.gradle:atak-gradle-takdev:$takdevVersion")
    }
}

allprojects {
    repositories {
        google()
        mavenCentral()
        mavenLocal()
    }
}
