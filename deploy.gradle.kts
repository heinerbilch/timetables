// deploy.gradle.kts — Deploy-Task fuer die FreeBSD-Instanz auf Scaleway.
// Konfiguration in ~/.gradle/gradle.properties:
//   deploy.host=heiner@timetables.bilch.eu   (Login auf der Instanz)
//   deploy.dir=/home/heiner/timetables        (Zielverzeichnis auf der Instanz)
//   deploy.user=timetables                    (User/Group fuer chown, falls abweichend)
//   deploy.service=timetables                 (rc.d-Servicename fuer den Restart)
//   deploy.sudo=false                         (true = mkdir/chown/service per "sudo -n")
// Aufruf: ./gradlew deploy

val deployHost = (findProperty("deploy.host") as String?) ?: "heiner@timetables.bilch.eu"
val deployDir = (findProperty("deploy.dir") as String?) ?: "/vol1/timetables"
val deployUser = (findProperty("deploy.user") as String?) ?: "timetables"
val deployService = (findProperty("deploy.service") as String?) ?: "timetables"
val deploySudo = ((findProperty("deploy.sudo") as String?) ?: "false").toBoolean()

val sudo = if (deploySudo) "sudo -n " else ""

val bootJarProvider = tasks.named("bootJar")
val jarFileProvider = bootJarProvider.map { it.outputs.files.singleFile }

val prepareDir = tasks.register<Exec>("deployPrepareDir") {
    group = "deploy"
    description = "Legt das Deploy-Verzeichnis auf der Instanz an."
    commandLine("ssh", deployHost, "${sudo}mkdir -p $deployDir && ${sudo}chown -R $deployUser:$deployUser $deployDir")
}

val copyJar = tasks.register<Exec>("deployCopyJar") {
    group = "deploy"
    description = "Kopiert das Fat-Jar auf die Instanz."
    dependsOn(bootJarProvider, prepareDir)
    doFirst {
        val jarFile = jarFileProvider.get()
        println("Deploye ${jarFile.name} nach $deployHost:$deployDir")
        // staging in /tmp: deployDir gehoert dem Service-User, Login-User hat dort kein Schreibrecht
        setCommandLine("scp", jarFile.absolutePath, "$deployHost:/tmp/timetables.jar.new")
    }
}

val activateJar = tasks.register<Exec>("deployActivateJar") {
    group = "deploy"
    description = "Aktiviert das neue Jar atomar und startet den Dienst neu."
    dependsOn(copyJar)
    // atomarer Wechsel: altes Jar bleibt als .prev liegen, Service startet neu
    // mv/chown im deployDir brauchen root (dir gehoert dem Service-User) -> sudo -n
    commandLine("ssh", deployHost,
        "cd $deployDir && { ${sudo}mv -f timetables.jar timetables.jar.prev 2>/dev/null || true; } && " +
        "${sudo}mv /tmp/timetables.jar.new $deployDir/timetables.jar && " +
        "${sudo}chown $deployUser:$deployUser $deployDir/timetables.jar && " +
        "${sudo}service $deployService restart")
}

tasks.register("deploy") {
    group = "deploy"
    description = "Baut das Fat-Jar, kopiert es auf die Instanz und startet den Dienst neu."
    dependsOn(activateJar)
    doLast {
        println("Fertig. Log-Check: ssh $deployHost tail -f /var/log/timetables.log")
    }
}
