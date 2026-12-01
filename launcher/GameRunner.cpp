#include "GameRunner.hpp"

#include <QDir>
#include <QCoreApplication>
#include <QFileInfo>
#include <QProcessEnvironment>
#if defined(Q_OS_ANDROID)
#include <QJniEnvironment>
#include <QJniObject>
#include <QMetaObject>
#include <QPointer>
#include <jni.h>
#endif

#include "LauncherPaths.hpp"

#if defined(Q_OS_ANDROID)
namespace
{
QPointer<GameRunner> gActiveAndroidRunner;

jobjectArray ToJavaStringArray(QJniEnvironment& env, const QStringList& values)
{
    jclass stringClass = env.findClass("java/lang/String");
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(values.size()), stringClass, nullptr);
    for (int i = 0; i < values.size(); ++i)
    {
        jstring item = env->NewStringUTF(values[i].toUtf8().constData());
        env->SetObjectArrayElement(array, i, item);
        env->DeleteLocalRef(item);
    }
    return array;
}
}

extern "C" JNIEXPORT void JNICALL Java_xyz_lcereborn_client_QtLauncherActivity_nativeOnGameFinished(
    JNIEnv*, jclass, jint exitCode, jboolean crashed)
{
    QPointer<GameRunner> runner = gActiveAndroidRunner;
    if (!runner)
        return;
    QMetaObject::invokeMethod(
        runner.data(),
        [runner, exitCode, crashed] {
            if (runner)
                runner->OnAndroidGameFinished(static_cast<int>(exitCode), crashed != JNI_FALSE);
        },
        Qt::QueuedConnection);
}
#endif

GameRunner::GameRunner(QObject* parent) : QObject(parent), mOutput(LogLevel::Info), mErrors(LogLevel::Warn)
{
    mProcess.setProcessChannelMode(QProcess::SeparateChannels);
    connect(&mProcess, &QProcess::readyReadStandardOutput, this,
            [this] { emit Output(mOutput.Feed(mProcess.readAllStandardOutput())); });
    connect(&mProcess, &QProcess::readyReadStandardError, this,
            [this] { emit Output(mErrors.Feed(mProcess.readAllStandardError())); });
    connect(&mProcess, &QProcess::started, this, &GameRunner::Started);
    connect(&mProcess, &QProcess::finished, this, [this](int exitCode, QProcess::ExitStatus status) {
        emit Output(mOutput.Feed(mProcess.readAllStandardOutput()) + mOutput.Finish());
        emit Output(mErrors.Feed(mProcess.readAllStandardError()) + mErrors.Finish());
        emit Finished(exitCode, status == QProcess::CrashExit);
    });
}

GameRunner::~GameRunner()
{
    disconnect(&mProcess, nullptr, this, nullptr);
    Stop();
}

QString GameRunner::CheckGameReady()
{
#if !defined(Q_OS_ANDROID)
    if (!QFileInfo(LauncherPaths::GameExecutable()).isFile())
        return QString("The game executable is missing: %1")
            .arg(QDir::toNativeSeparators(LauncherPaths::GameExecutable()));
#endif
    if (!QFileInfo(LauncherPaths::ContentCheckFile()).isFile())
        return QString("The game files aren't imported yet.");
    if (!QFileInfo(LauncherPaths::ResourcesDir() + "/ui").isDir())
        return QString("The launcher's resources folder is missing: %1")
            .arg(QDir::toNativeSeparators(LauncherPaths::ResourcesDir()));
    return QString();
}

QStringList GameRunner::Arguments(const Profile& profile)
{
    const QString gameDir = ProfileStore::GameDirFor(profile);
    QStringList arguments;
    arguments << "--username" << profile.username << "--uuid" << profile.uuid << "--content-dir"
              << LauncherPaths::AssetsDir() << "--resource-dir" << LauncherPaths::ResourcesDir() << "--save-dir"
              << gameDir + "/saves" << "--packs-dir" << gameDir + "/packs" << "--log-dir" << gameDir + "/logs"
              << "--split-screen" << (profile.splitScreen ? "on" : "off")
              << "--join-prompt" << (profile.joinPrompt ? "on" : "off") << "--profiles"
              << LauncherPaths::ProfilesFile();
    if (!profile.language.isEmpty())
        arguments << "--language" << profile.language;
    return arguments;
}

bool GameRunner::Prepare(const Profile& profile, QString* error)
{
    if (IsRunning())
    {
        *error = "The game is already running.";
        return false;
    }
    const QString problem = CheckGameReady();
    if (!problem.isEmpty())
    {
        *error = problem;
        return false;
    }
    const QString gameDir = ProfileStore::GameDirFor(profile);
    if (!QDir().mkpath(gameDir))
    {
        *error = QString("The game folder %1 could not be created.").arg(QDir::toNativeSeparators(gameDir));
        return false;
    }
    return true;
}

bool GameRunner::Start(const Profile& profile, QString* error, const QString& liveDirectory,
                       const QString& liveUserId, const QString& liveSkinPath, const QString& liveCapePath,
                       const QString& liveToken)
{
    if (!Prepare(profile, error))
        return false;
    mOutput = LogParser(LogLevel::Info);
    mErrors = LogParser(LogLevel::Warn);
    QStringList arguments = Arguments(profile);
    if (!liveDirectory.isEmpty()) {
        const int index = arguments.indexOf("--profiles");
        if (index >= 0) arguments[index + 1] = liveDirectory + "/profiles.json";
    }
#if defined(Q_OS_ANDROID)
    QStringList envKeys;
    QStringList envValues;
    envKeys << "LCE_PROFILE_ID";
    envValues << profile.id;
    if (!liveDirectory.isEmpty()) { envKeys << "LCE_LIVE_DIR"; envValues << liveDirectory; }
    if (profile.live && !profile.uuid.isEmpty()) { envKeys << "LCE_LIVE_ACCOUNT_UUID"; envValues << profile.uuid; }
    if (profile.live && !profile.username.isEmpty()) { envKeys << "LCE_LIVE_USERNAME"; envValues << profile.username; }
    if (!liveUserId.isEmpty()) { envKeys << "LCE_LIVE_USER_ID"; envValues << liveUserId; }
    if (!liveSkinPath.isEmpty()) { envKeys << "LCE_LIVE_SKIN_PATH"; envValues << liveSkinPath; }
    if (!liveCapePath.isEmpty()) { envKeys << "LCE_LIVE_CAPE_PATH"; envValues << liveCapePath; }

    QJniEnvironment env;
    jobjectArray jArgs = ToJavaStringArray(env, arguments);
    jobjectArray jKeys = ToJavaStringArray(env, envKeys);
    jobjectArray jValues = ToJavaStringArray(env, envValues);
    QJniObject jToken = QJniObject::fromString(liveToken);

    gActiveAndroidRunner = this;
    const jboolean started = QJniObject::callStaticMethod<jboolean>(
        "xyz/lcereborn/client/QtLauncherActivity",
        "launchGame",
        "([Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;Ljava/lang/String;)Z",
        jArgs, jKeys, jValues, jToken.object<jstring>());

    env->DeleteLocalRef(jArgs);
    env->DeleteLocalRef(jKeys);
    env->DeleteLocalRef(jValues);

    if (started == JNI_FALSE)
    {
        gActiveAndroidRunner.clear();
        *error = "The Android game activity could not be started.";
        return false;
    }
    mAndroidRunning = true;
    emit Started();
    return true;
#else
    Q_UNUSED(liveToken);
    QString executable = LauncherPaths::GameExecutable();
    // Keep the same executable/firewall identity for LAN and Live launches.
    if (!QFileInfo(executable).isFile())
    {
        *error = QString("The Live game executable is missing: %1").arg(QDir::toNativeSeparators(executable));
        return false;
    }
    mProcess.setProgram(executable);
    mProcess.setArguments(arguments);
    mProcess.setWorkingDirectory(ProfileStore::GameDirFor(profile));
    QProcessEnvironment environment = QProcessEnvironment::systemEnvironment();
    environment.remove("LCE_LIVE_DIR");
    environment.remove("LCE_LIVE_USER_ID");
    environment.remove("LCE_LIVE_SKIN_PATH");
    environment.remove("LCE_LIVE_CAPE_PATH");
    environment.insert("LCE_PROFILE_ID", profile.id);
    if (!liveDirectory.isEmpty()) environment.insert("LCE_LIVE_DIR", liveDirectory);
    if (!liveUserId.isEmpty()) environment.insert("LCE_LIVE_USER_ID", liveUserId);
    if (!liveSkinPath.isEmpty()) environment.insert("LCE_LIVE_SKIN_PATH", liveSkinPath);
    if (!liveCapePath.isEmpty()) environment.insert("LCE_LIVE_CAPE_PATH", liveCapePath);
    mProcess.setProcessEnvironment(environment);
    mProcess.start();
    if (!mProcess.waitForStarted(10000))
    {
        *error = QString("The game could not be started: %1").arg(mProcess.errorString());
        return false;
    }
    return true;
#endif
}

bool GameRunner::StartDetached(const Profile& profile, QString* error)
{
#if defined(Q_OS_ANDROID)
    return Start(profile, error);
#else
    if (!Prepare(profile, error))
        return false;
    QProcess process;
    process.setProgram(LauncherPaths::GameExecutable());
    process.setArguments(Arguments(profile));
    process.setWorkingDirectory(ProfileStore::GameDirFor(profile));
    QProcessEnvironment environment = QProcessEnvironment::systemEnvironment();
    for (const auto* key : {"LCE_LIVE_DIR", "LCE_LIVE_USER_ID", "LCE_LIVE_SKIN_PATH", "LCE_LIVE_CAPE_PATH"})
        environment.remove(key);
    environment.insert("LCE_PROFILE_ID", profile.id);
    process.setProcessEnvironment(environment);
    if (!process.startDetached())
    {
        *error = "The game could not be started.";
        return false;
    }
    return true;
#endif
}

void GameRunner::Stop()
{
#if defined(Q_OS_ANDROID)
    if (!mAndroidRunning)
        return;
    QJniObject::callStaticMethod<void>("xyz/lcereborn/client/QtLauncherActivity", "stopGame", "()V");
    mAndroidRunning = false;
#else
    if (!IsRunning())
        return;
    mProcess.terminate();
    if (!mProcess.waitForFinished(3000))
    {
        mProcess.kill();
        mProcess.waitForFinished(3000);
    }
#endif
}

#if defined(Q_OS_ANDROID)
void GameRunner::OnAndroidGameFinished(int exitCode, bool crashed)
{
    mAndroidRunning = false;
    emit Finished(exitCode, crashed);
}
#endif
