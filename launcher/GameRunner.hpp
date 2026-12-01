#ifndef LAUNCHER_GAMERUNNER_HPP
#define LAUNCHER_GAMERUNNER_HPP

#include <QObject>
#include <QProcess>
#include <QStringList>

#include "GameLog.hpp"
#include "Profiles.hpp"

class GameRunner : public QObject
{
    Q_OBJECT

public:
    explicit GameRunner(QObject* parent = nullptr);
    ~GameRunner() override;

    static QString CheckGameReady();
    static QStringList Arguments(const Profile& profile);

    bool Start(const Profile& profile, QString* error, const QString& liveDirectory = QString(),
               const QString& liveUserId = QString(), const QString& liveSkinPath = QString(),
               const QString& liveCapePath = QString(), const QString& liveToken = QString());
    bool StartDetached(const Profile& profile, QString* error);
#if defined(Q_OS_ANDROID)
    bool IsRunning() const { return mAndroidRunning; }
#else
    bool IsRunning() const { return mProcess.state() != QProcess::NotRunning; }
#endif
    void Stop();
#if defined(Q_OS_ANDROID)
    void OnAndroidGameFinished(int exitCode, bool crashed);
#endif

signals:
    void Output(const QVector<LogEntry>& entries);
    void Started();
    void Finished(int exitCode, bool crashed);

private:
    bool Prepare(const Profile& profile, QString* error);
#if defined(Q_OS_ANDROID)
    bool mAndroidRunning = false;
#endif

    QProcess mProcess;
    LogParser mOutput;
    LogParser mErrors;
};

#endif
