#include "LauncherPaths.hpp"

#include <QCoreApplication>
#include <QDir>
#include <QFileInfo>
#include <QStandardPaths>
#if defined(Q_OS_ANDROID)
#include <QJniObject>
#endif

namespace LauncherPaths
{
QString InstallDir()
{
    return QDir(QCoreApplication::applicationDirPath()).absolutePath();
}

QString DataDir()
{
#if defined(Q_OS_WIN)
    return InstallDir();
#elif defined(Q_OS_ANDROID)
    const QJniObject base = QJniObject::callStaticObjectMethod(
        "xyz/lcereborn/client/QtLauncherActivity", "getBaseAppDir", "()Ljava/lang/String;");
    if (base.isValid())
    {
        const QString path = base.toString();
        if (!path.isEmpty())
            return QDir(path).absolutePath();
    }
    return QDir(QStandardPaths::writableLocation(QStandardPaths::AppDataLocation)).absolutePath();
#else
    // The Linux install folder can be read-only (an AppImage), so the data lives in the user's data folder.
    return QDir(QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation) + "/LCEReborn").absolutePath();
#endif
}

QString AssetsDir()
{
#if defined(Q_OS_ANDROID)
    return DataDir() + "/content";
#else
    const QString bundled = InstallDir() + "/assets";
    if (QFileInfo(bundled + "/Common/Media/MediaWiiU.arc").isFile())
        return bundled;
    return DataDir() + "/assets";
#endif
}

QString ResourcesDir()
{
#if defined(Q_OS_ANDROID)
    return DataDir() + "/resources";
#else
    return InstallDir() + "/resources";
#endif
}

QString GameExecutable()
{
#if defined(Q_OS_WIN)
    return InstallDir() + "/LCEReborn.exe";
#else
    return InstallDir() + "/LCEReborn";
#endif
}

QString ProfilesFile()
{
    return DataDir() + "/launcher_profiles.json";
}

QString SettingsFile()
{
    return DataDir() + "/launcher.ini";
}

QString NewsCacheFile()
{
    return DataDir() + "/launcher_news.json";
}

QString PreparedManifest()
{
    return AssetsDir() + "/.prepared.json";
}

QString ContentCheckFile()
{
    return AssetsDir() + "/Common/Media/MediaWiiU.arc";
}

bool RunsFromAppImage()
{
    return qEnvironmentVariableIsSet("APPIMAGE");
}
}
