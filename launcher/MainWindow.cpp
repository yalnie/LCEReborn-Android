#include "MainWindow.hpp"

#include "LiveCosmeticPack.hpp"

#include <QApplication>
#include <QCoreApplication>
#include <QCloseEvent>
#include <QDesktopServices>
#include <QDir>
#include <QFileInfo>
#include <QFile>
#include <QSaveFile>
#include <QFrame>
#include <QDateTime>
#include <QGuiApplication>
#include <QScreen>
#include <QPropertyAnimation>
#include <QEasingCurve>
#include <QHBoxLayout>
#include <QLabel>
#include <QPointer>
#include <QJsonDocument>
#include <QJsonObject>
#include <QJsonArray>
#include <QInputDialog>
#include <QImage>
#include <QMessageBox>
#include <QMenu>
#include <QSystemTrayIcon>
#include <QNetworkAccessManager>
#include <QNetworkReply>
#include <QNetworkRequest>
#include <QPainter>
#include <QPushButton>
#include <QSettings>
#include <QStackedWidget>
#include <QStandardPaths>
#include <QTemporaryDir>
#include <QTemporaryFile>
#include <QProcess>
#include <QTimer>
#include <QUrl>
#include <QVBoxLayout>
#include <memory>
#include <string>

#ifdef Q_OS_WIN
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <shellapi.h>
#include <wincrypt.h>
#include <mmsystem.h>
#pragma comment(lib, "Crypt32.lib")
#endif

#include "BuildVersion.hpp"
#include "GameArt.hpp"
#include "GameRunner.hpp"
#include "LauncherPaths.hpp"
#include "LiveJoin.hpp"
#include "NewsTab.hpp"
#include "ProfileDialog.hpp"
#include "ProfilePopup.hpp"
#include "Profiles.hpp"
#include "ProfilesTab.hpp"
#include "SetupPage.hpp"
#include "Skins.hpp"
#include "Widgets.hpp"

namespace
{
#ifdef Q_OS_WIN
unsigned int gLiveInviteSoundGeneration = 0;
#endif

void PlayLiveInviteSound(QObject* context)
{
#ifdef Q_OS_WIN
    const unsigned int generation = ++gLiveInviteSoundGeneration;
    mciSendStringW(L"close LCEInviteSound", nullptr, 0, nullptr);
    const QString soundPath = QDir::toNativeSeparators(
        QDir(QCoreApplication::applicationDirPath()).filePath("resources/xbox-360-achievement-sound.mp3"));
    const QString open = QString("open \"%1\" type mpegvideo alias LCEInviteSound").arg(soundPath);
    if (mciSendStringW(reinterpret_cast<LPCWSTR>(open.utf16()), nullptr, 0, nullptr) == 0
        && mciSendStringW(L"play LCEInviteSound", nullptr, 0, nullptr) == 0)
    {
        QTimer::singleShot(10000, context, [generation] {
            if (generation == gLiveInviteSoundGeneration)
            {
                mciSendStringW(L"stop LCEInviteSound", nullptr, 0, nullptr);
                mciSendStringW(L"close LCEInviteSound", nullptr, 0, nullptr);
            }
        });
        return;
    }
    mciSendStringW(L"close LCEInviteSound", nullptr, 0, nullptr);
#else
    Q_UNUSED(context);
#endif
    QApplication::beep();
}
}

namespace
{
enum Page
{
    NewsPage,
    LogPage,
    ProfilesPage,
    PageCount
};

const char* const kPageNames[PageCount] = {"News", "Game Log", "Profiles"};
const int kBottomRowHeight = 62;

bool SaveLiveToken(const QString& token)
{
    QSettings settings(LauncherPaths::SettingsFile(), QSettings::IniFormat);
    if (token.isEmpty()) { settings.remove("live/protectedSession"); settings.sync(); return settings.status() == QSettings::NoError; }
#ifdef Q_OS_WIN
    QByteArray bytes = token.toUtf8();
    DATA_BLOB input{static_cast<DWORD>(bytes.size()), reinterpret_cast<BYTE*>(bytes.data())};
    DATA_BLOB output{};
    if (!CryptProtectData(&input, L"LCE Live", nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &output)) return false;
    const QByteArray encrypted(reinterpret_cast<const char*>(output.pbData), static_cast<int>(output.cbData));
    LocalFree(output.pbData);
    settings.setValue("live/protectedSession", QString::fromLatin1(encrypted.toBase64()));
    settings.sync();
    return settings.status() == QSettings::NoError;
#else
    return false;
#endif
}

QString LoadLiveToken()
{
#ifdef Q_OS_WIN
    QSettings settings(LauncherPaths::SettingsFile(), QSettings::IniFormat);
    QByteArray encrypted = QByteArray::fromBase64(settings.value("live/protectedSession").toByteArray());
    if (encrypted.isEmpty()) return QString();
    DATA_BLOB input{static_cast<DWORD>(encrypted.size()), reinterpret_cast<BYTE*>(encrypted.data())};
    DATA_BLOB output{};
    if (!CryptUnprotectData(&input, nullptr, nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &output)) return QString();
    const QString token = QString::fromUtf8(reinterpret_cast<const char*>(output.pbData), static_cast<int>(output.cbData));
    SecureZeroMemory(output.pbData, output.cbData);
    LocalFree(output.pbData);
    return token;
#else
    return QString();
#endif
}
}

MainWindow::MainWindow(ProfileStore& store, QWidget* parent)
    : QMainWindow(parent), mStore(store), mRunner(new GameRunner(this)), mLiveNetwork(new QNetworkAccessManager(this)),
      mLiveButton(new GameButton("Live Sign In", this)), mPanorama(new Panorama(this)),
      mRoot(new QStackedWidget(mPanorama)), mShellLayout(nullptr), mTabs(new TabbedPanel(this)),
      mPages(new QStackedWidget(this)), mSetup(new SetupPage(this)), mNews(new NewsTab(this)),
      mLog(new GameLogTab(this)), mProfileButton(new GameButton(QString(), this)), mPlay(new PlayButton(this)),
      mStatus(new ShadowLabel(QString(), 16, this))
{
    setWindowTitle(QString("LCEReborn Launcher - %1").arg(BuildVersion()));
    resize(1280, 720);
#if defined(Q_OS_ANDROID)
    setMinimumSize(0, 0);
#else
    setMinimumSize(960, 600);
#endif

    mPages->addWidget(mNews);
    mPages->addWidget(mLog);
    auto* profiles = new ProfilesTab(mStore, this);
    mPages->addWidget(profiles);
    for (const char* name : kPageNames)
        mTabs->AddTab(name);
    mTabs->SetContent(mPages);
    connect(mTabs, &TabbedPanel::CurrentChanged, mPages, &QStackedWidget::setCurrentIndex);

    auto* corner = new QWidget(this);
    auto* cornerLayout = new QHBoxLayout(corner);
    cornerLayout->setContentsMargins(0, 0, 0, 0);
    cornerLayout->setSpacing(12);
    auto* mark = new QLabel(corner);
    mark->setPixmap(QPixmap(":/launcher/mark.png").scaled(32, 32, Qt::KeepAspectRatio, Qt::SmoothTransformation));
    mark->setFixedSize(32, 32);
    cornerLayout->addStretch(1);
    mLiveButton->SetPixelSize(14);
    mLiveButton->SetReadableFont(true);
    mLiveButton->setFixedSize(150, 40);
    cornerLayout->addWidget(mLiveButton);
    cornerLayout->addWidget(mark);
    cornerLayout->addWidget(new ShadowLabel("LCE Reborn", 24, corner));
    mTabs->SetCorner(corner);

    mProfileButton->SetPixelSize(20);
    mProfileButton->setFixedSize(360, kBottomRowHeight);
    mPlay->setFixedSize(280, kBottomRowHeight);
    auto* update = new GameButton("Update", this);
    mUpdateButton = update;
    update->SetPixelSize(20);
    update->setFixedSize(150, kBottomRowHeight);
    update->hide();
    auto* build = new ShadowLabel(QString("Build %1").arg(BuildVersion()), 16, this);
    auto* statusColumn = new QVBoxLayout;
    statusColumn->setSpacing(6);
    statusColumn->addStretch(1);
    statusColumn->addWidget(mStatus);
    statusColumn->addWidget(build);
    statusColumn->addStretch(1);

    auto* bottomRow = new QHBoxLayout;
    bottomRow->setSpacing(20);
    bottomRow->addWidget(mProfileButton);
    bottomRow->addLayout(statusColumn, 1);
    bottomRow->addWidget(update);
    bottomRow->addWidget(mPlay);

    auto* shell = new QWidget(this);
    mShellLayout = new QVBoxLayout(shell);
    mShellLayout->setSpacing(12);
    mShellLayout->addWidget(mTabs, 1);
    mShellLayout->addLayout(bottomRow);

    mRoot->addWidget(mSetup);
    mRoot->addWidget(shell);
    auto* rootLayout = new QVBoxLayout(mPanorama);
    rootLayout->setContentsMargins(0, 0, 0, 0);
    rootLayout->addWidget(mRoot);
    setCentralWidget(mPanorama);

    if (QSystemTrayIcon::isSystemTrayAvailable())
    {
        mTrayIcon = new QSystemTrayIcon(QApplication::windowIcon(), this);
        mTrayIcon->setToolTip("LCEReborn Live");
        QMenu* trayMenu = new QMenu(this);
        QAction* open = trayMenu->addAction("Open LCEReborn Live");
        QAction* quit = trayMenu->addAction("Exit LCEReborn Live");
        connect(open, &QAction::triggered, this, [this] { showNormal(); raise(); activateWindow(); });
        connect(quit, &QAction::triggered, this, [this] {
            mQuitRequested = true;
            const bool accepted = close();
            mQuitRequested = false;
            // Closing an already hidden window does not emit lastWindowClosed.
            // Quit explicitly, but only after closeEvent's confirmations pass.
            if (accepted) QApplication::quit();
        });
        connect(mTrayIcon, &QSystemTrayIcon::activated, this, [this](QSystemTrayIcon::ActivationReason reason) {
            if (reason == QSystemTrayIcon::Trigger || reason == QSystemTrayIcon::DoubleClick)
            { showNormal(); raise(); activateWindow(); }
        });
        mTrayIcon->setContextMenu(trayMenu);
        mTrayIcon->show();
    }

    connect(&mStore, &ProfileStore::Changed, this, &MainWindow::RefreshProfiles);
    connect(mProfileButton, &GameButton::clicked, this, &MainWindow::ShowProfileMenu);
    connect(mPlay, &PlayButton::clicked, this, &MainWindow::Play);
    connect(mLiveButton, &GameButton::clicked, this, &MainWindow::LiveAccount);
    QTimer* liveNotifications = new QTimer(this);
    liveNotifications->setInterval(4000);
    connect(liveNotifications, &QTimer::timeout, this, [this] {
        PollLiveInvites();
        PollLiveFriendRequests();
    });
    liveNotifications->start();
    QTimer* presence = new QTimer(this);
    presence->setInterval(3000);
    connect(presence, &QTimer::timeout, this, &MainWindow::SendLivePresence);
    presence->start();
    QTimer* cosmetics = new QTimer(this);
    cosmetics->setInterval(5 * 60 * 1000);
    connect(cosmetics, &QTimer::timeout, this, [this] { if (!mLiveToken.isEmpty()) RefreshLiveCosmetics(); });
    cosmetics->start();
    connect(mRunner, &GameRunner::Output, mLog, &GameLogTab::Add);
    connect(mRunner, &GameRunner::Started, this, &MainWindow::OnGameStarted);
    connect(mRunner, &GameRunner::Finished, this, &MainWindow::OnGameFinished);
    connect(mSetup, &SetupPage::Message, mLog, &GameLogTab::AddLauncherMessage);
    connect(mSetup, &SetupPage::Imported, this, &MainWindow::OnImported);
    connect(mSetup, &SetupPage::BackRequested, this, [this] { mRoot->setCurrentIndex(1); });
    connect(mNews, &NewsTab::UpdateChecked, this,
            [this, update](const QString& newerName, const QString& installerUrl, const QString& releaseUrl) {
        mUpdateName = newerName;
        mUpdateInstallerUrl = installerUrl;
        mUpdateReleaseUrl = releaseUrl;
        update->setVisible(!newerName.isEmpty());
        update->setEnabled(!installerUrl.isEmpty() || !releaseUrl.isEmpty());
        update->setToolTip(installerUrl.isEmpty() ? QString("%1 is available; its installer is not published yet.").arg(newerName)
                                                   : QString("Download and install %1.").arg(newerName));
    });
    connect(update, &GameButton::clicked, this, &MainWindow::DownloadLauncherUpdate);
    connect(profiles, &ProfilesTab::ReimportRequested, this, [this] {
        if (mRunner->IsRunning())
        {
            QMessageBox::information(this, "Re-import Game Files", "Close the game before importing its files again.");
            return;
        }
        mSetup->SetCanGoBack(true);
        mRoot->setCurrentIndex(0);
    });
    connect(profiles, &ProfilesTab::BrowserJoinsRequested, this, [this] {
        const bool ok = LiveJoin::RegisterBrowserHandler();
        QMessageBox::information(this, "LCE Live", ok
            ? "Browser joins enabled for this launcher. If you move the portable copy, enable browser joins again."
            : "Could not register browser joins. Check that a desktop environment and its URL handler tools are available.");
    });

    QSettings settings(LauncherPaths::SettingsFile(), QSettings::IniFormat);
    restoreGeometry(settings.value("window/geometry").toByteArray());
    const int page = settings.value("window/page", NewsPage).toInt();
    ShowPage(page >= 0 && page < PageCount ? page : NewsPage);
    const bool imported = QFileInfo(LauncherPaths::ContentCheckFile()).isFile();
    mRoot->setCurrentIndex(imported ? 1 : 0);
    if (imported && !settings.value("notices/packsFolder", false).toBool())
        QTimer::singleShot(0, this, &MainWindow::ShowPacksNotice);

    RefreshProfiles();
    RestoreLiveSession();
}

void MainWindow::DownloadLauncherUpdate()
{
#ifdef Q_OS_LINUX
    const bool appImage = LauncherPaths::RunsFromAppImage();
    const QString target = appImage && !mUpdateInstallerUrl.isEmpty() ? mUpdateInstallerUrl : mUpdateReleaseUrl;
    const QUrl url(target);
    if (!url.isValid() || url.scheme() != "https" || (url.host() != "github.com" && url.host() != "objects.githubusercontent.com"))
    {
        QMessageBox::warning(this, "Update LCEReborn Live", "The release download URL is invalid.");
        return;
    }
    QMessageBox::information(this, "Update LCEReborn Live", appImage
        ? "The Linux update will open in your browser. Download the new AppImage, then replace the current one."
        : "The release page will open in your browser. Download the new portable archive, then replace the current folder.");
    QDesktopServices::openUrl(url);
#elif defined(Q_OS_WIN)
    if (mUpdateName.isEmpty())
        return;
    const QString installedPath = QDir::cleanPath(LauncherPaths::InstallDir());
    const QString setupPath = QDir::cleanPath(QDir(qEnvironmentVariable("LOCALAPPDATA"))
                                                   .filePath("Programs/LCEReborn Live"));
    if (installedPath.compare(setupPath, Qt::CaseInsensitive) != 0)
    {
        QMessageBox::information(this, "Update LCEReborn Live",
                                 "This is a portable copy. The release page will open so you can download the new portable archive.");
        if (!mUpdateReleaseUrl.isEmpty())
            QDesktopServices::openUrl(QUrl(mUpdateReleaseUrl));
        return;
    }
    if (mUpdateInstallerUrl.isEmpty())
    {
        QMessageBox::information(this, "Update LCEReborn Live", "The installer is not attached to this release yet.");
        return;
    }
    if (mRunner->IsRunning())
    {
        QMessageBox::information(this, "Update LCEReborn Live", "Close the game before updating the launcher.");
        return;
    }
    const auto answer = QMessageBox::question(
        this, "Update LCEReborn Live",
        QString("Download %1? The launcher will close, install the update, and reopen automatically.").arg(mUpdateName),
        QMessageBox::Yes | QMessageBox::No, QMessageBox::Yes);
    if (answer != QMessageBox::Yes)
        return;

    const QUrl url(mUpdateInstallerUrl);
    if (!url.isValid() || url.scheme() != "https" || url.host() != "github.com")
    {
        QMessageBox::warning(this, "Update LCEReborn Live", "The release download URL is invalid.");
        return;
    }

    auto* file = new QTemporaryFile(QDir(QStandardPaths::writableLocation(QStandardPaths::TempLocation))
                                        .filePath("LCEReborn-Live-Update-XXXXXX.exe"), this);
    file->setAutoRemove(false);
    if (!file->open())
    {
        file->deleteLater();
        QMessageBox::warning(this, "Update LCEReborn Live", "Could not create a temporary installer file.");
        return;
    }
    if (mUpdateButton) mUpdateButton->setEnabled(false);
    SetStatus("Downloading launcher update…", GameColours::kWarning);

    QNetworkRequest request(url);
    request.setRawHeader("User-Agent", "LCEReborn-Launcher");
    request.setRawHeader("Accept", "application/octet-stream");
    request.setTransferTimeout(60000);
    QNetworkReply* reply = mLiveNetwork->get(request);
    connect(reply, &QNetworkReply::readyRead, this, [this, reply, file] {
        if (file->write(reply->readAll()) < 0)
            reply->abort();
    });
    connect(reply, &QNetworkReply::downloadProgress, this, [this](qint64 received, qint64 total) {
        if (total > 0)
            SetStatus(QString("Downloading update… %1%").arg((received * 100) / total), GameColours::kWarning);
    });
    connect(reply, &QNetworkReply::finished, this, [this, reply, file] {
        const QByteArray remaining = reply->readAll();
        bool saved = remaining.isEmpty() || file->write(remaining) == remaining.size();
        const QString error = reply->errorString();
        reply->deleteLater();
        saved = saved && reply->error() == QNetworkReply::NoError && file->flush() && file->size() > 1024;
        file->seek(0);
        saved = saved && file->read(2) == QByteArray("MZ", 2);
        const QString installerPath = file->fileName();
        file->close();
        delete file; // Release the download handle before asking Windows to execute the file.
        if (!saved)
        {
            if (mUpdateButton) mUpdateButton->setEnabled(true);
            QFile::remove(installerPath);
            SetStatus("Update download failed", GameColours::kWarning);
            QMessageBox::warning(this, "Update LCEReborn Live", QString("The installer could not be downloaded: %1").arg(error));
            return;
        }
#ifdef Q_OS_WIN
        QTemporaryDir helperDirectory(QDir(QStandardPaths::writableLocation(QStandardPaths::TempLocation))
                                          .filePath("LCEReborn-Live-Updater-XXXXXX"));
        const QString helperSource = QDir(LauncherPaths::InstallDir()).filePath("LCERebornUpdateHelper.exe");
        const QString helperPath = QDir(helperDirectory.path()).filePath("LCERebornUpdateHelper.exe");
        const QString launcherPath = QCoreApplication::applicationFilePath();
        qint64 helperPid = 0;
        if (!helperDirectory.isValid() || !QFile::copy(helperSource, helperPath)
            || !QProcess::startDetached(helperPath,
                                        { installerPath, launcherPath, QString::number(GetCurrentProcessId()) },
                                        helperDirectory.path(), &helperPid))
        {
            if (mUpdateButton) mUpdateButton->setEnabled(true);
            SetStatus("Could not start the update helper", GameColours::kWarning);
            QMessageBox::warning(this, "Update LCEReborn Live",
                                 QString("The update was downloaded, but its helper could not start.\n\n"
                                         "The installer was kept here:\n%1")
                                     .arg(QDir::toNativeSeparators(installerPath)));
            return;
        }
        helperDirectory.setAutoRemove(false);
        mQuitRequested = true;
        QApplication::quit();
        return;
#else
        if (!QProcess::startDetached(installerPath, {}))
        {
            if (mUpdateButton) mUpdateButton->setEnabled(true);
            SetStatus("Could not start the installer", GameColours::kWarning);
            QMessageBox::warning(this, "Update LCEReborn Live",
                                 QString("The installer downloaded, but could not be started. The file was kept here:\n%1")
                                     .arg(QDir::toNativeSeparators(installerPath)));
            return;
        }
#endif
#ifndef Q_OS_WIN
        close();
#endif
    });
#endif
}

void MainWindow::ShowPage(int index)
{
    mTabs->SetCurrent(index);
    mPages->setCurrentIndex(index);
}

void MainWindow::LiveAccount()
{
    if (const Profile* profile = mStore.Selected())
        ProfileDialog::Run(this, mStore, *profile, false);
}

void MainWindow::RestoreLiveSession()
{
    connect(&mStore.Accounts(), &LiveAccounts::Changed, this, [this] {
        if (mLiveBridge && !mLiveDirectory.isEmpty()) {
            for (const auto& id : mGameAccountIds) {
                const auto* account = mStore.Accounts().Find(id);
                if (!account || !account->ready) {
                    mRevokedGameAccounts.insert(id);
                    QSaveFile state(mLiveDirectory + "/accounts/" + LiveAccounts::PlayerUuid(id) + "/auth.state");
                    if (state.open(QIODevice::WriteOnly)) { state.write("expired"); state.commit(); }
                    if (id.toLongLong() == mLiveUserId) mLiveToken.clear();
                }
            }
            QSaveFile revoked(mLiveDirectory + "/revoked-accounts.txt");
            if (revoked.open(QIODevice::WriteOnly)) {
                for (const auto& id : mRevokedGameAccounts) revoked.write(id.toUtf8() + '\n');
                revoked.commit();
            }
        }
        RefreshProfiles();
    });
    const QString profileId = mStore.SelectedId();
    auto* accountState = new QTimer(this);
    accountState->setInterval(1000);
    connect(accountState, &QTimer::timeout, this, [this] {
        if (!mLiveBridge || mLiveDirectory.isEmpty()) return;
        for (const auto& id : mGameAccountIds) {
            const auto* account = mStore.Accounts().Find(id);
            if (!account || !account->ready) continue;
            QFile state(mLiveDirectory + "/accounts/" + LiveAccounts::PlayerUuid(id) + "/auth.state");
            if (state.open(QIODevice::ReadOnly) && state.readAll().trimmed() == "expired")
                mStore.Accounts().Expire(id);
        }
    });
    accountState->start();
    mStore.Accounts().Restore(LoadLiveToken(), [this, profileId](QString id) {
        // Migrate only the initiating profile, without changing its offline UUID.
        if (const auto* found = mStore.Find(profileId)) {
            Profile profile = *found;
            if (!profile.live && profile.accountId.isEmpty()) {
                profile.live = true; profile.accountId = id;
                mStore.Put(profile); SaveProfiles();
            }
        }
        const auto* account = mStore.Accounts().Find(id);
        if (account && account->persisted) SaveLiveToken(QString());
        RefreshProfiles();
    });
}

void MainWindow::RefreshLiveCosmetics(std::function<void()> completion)
{
    if (mLiveToken.isEmpty())
    {
        if (completion) completion();
        return;
    }
    if (mCosmeticsRefreshPending)
    {
        if (completion) mCosmeticsReadyCallback = completion;
        return;
    }
    mCosmeticsRefreshPending = true;
    const QString session = mLiveToken;
    auto finish = [this, completion, session] {
        mCosmeticsRefreshPending = false;
        if (completion) completion();
        if (mCosmeticsReadyCallback)
        {
            std::function<void()> waiting = std::move(mCosmeticsReadyCallback);
            mCosmeticsReadyCallback = std::function<void()>();
            waiting();
        }
        if (mLiveToken != session && !mCosmeticsRefreshPending)
            RefreshLiveCosmetics();
    };

    QNetworkRequest request{QUrl("https://api.lcereborn.xyz/v1/me/cosmetics")};
    request.setRawHeader("Authorization", QByteArray("Bearer ") + session.toUtf8());
    request.setTransferTimeout(10000);
    QNetworkReply* metadataReply = mLiveNetwork->get(request);
    connect(metadataReply, &QNetworkReply::finished, this, [this, metadataReply, session, finish] {
        const int status = metadataReply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        const QJsonObject metadata = QJsonDocument::fromJson(metadataReply->readAll()).object();
        metadataReply->deleteLater();
        if (session != mLiveToken) { finish(); return; }
        const qint64 userId = metadata.value("user_id").toVariant().toLongLong();
        if (status != 200 || userId < 1)
        {
            if (status == 401)
            {
                const QString expiredId = QString::number(mLiveUserId);
                mLiveToken.clear(); mLiveName.clear(); mLiveUserId = 0;
                mStore.Accounts().SignOut(expiredId);
                mLiveButton->setText("Live Sign In");
                RefreshProfiles();
            }
            else mLog->AddLauncherMessage(LogLevel::Warn, "Could not load your Live skin and cape.");
            finish();
            return;
        }
        mLiveUserId = userId;
        const QString folder = LauncherPaths::DataDir() + "/live/cosmetics/" + QString::number(userId);
        if (!QDir().mkpath(folder)) { finish(); return; }
        const QString skinPath = folder + "/skin.png";
        const QString capePath = folder + "/cape.png";
        const bool hasSkin = metadata.value("skin").toBool();
        const bool hasCape = metadata.value("cape").toBool();
        auto remaining = std::make_shared<int>(2);
        auto oneFinished = [remaining, finish] {
            if (--(*remaining) == 0) finish();
        };
        const auto download = [this, session, userId, oneFinished](const QString& kind, const QString& path, bool present) {
            const bool skinAsset = kind == "skin";
            if (!present)
            {
                if (QFile::remove(path) && skinAsset)
                    mStore.NotifySkinsChanged();
                oneFinished();
                return;
            }
            QNetworkRequest assetRequest{QUrl(QString("https://api.lcereborn.xyz/v1/users/%1/%2").arg(userId).arg(kind))};
            assetRequest.setTransferTimeout(10000);
            QNetworkReply* assetReply = mLiveNetwork->get(assetRequest);
            connect(assetReply, &QNetworkReply::finished, this, [this, assetReply, session, path, skinAsset, oneFinished] {
                const int assetStatus = assetReply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
                const QByteArray bytes = assetReply->readAll();
                assetReply->deleteLater();
                if (session == mLiveToken && assetStatus == 200 && !bytes.isEmpty())
                {
                    QFile cached(path);
                    const bool unchanged = cached.open(QIODevice::ReadOnly) && cached.readAll() == bytes;
                    cached.close();
                    if (!unchanged)
                    {
                        QSaveFile file(path);
                        if (file.open(QIODevice::WriteOnly) && file.write(bytes) == bytes.size() &&
                            file.commit() && skinAsset)
                            mStore.NotifySkinsChanged();
                    }
                }
                oneFinished();
            });
        };
        download("skin", skinPath, hasSkin);
        download("cape", capePath, hasCape);
    });
}

void MainWindow::SendLivePresence()
{
    if (mLiveToken.isEmpty()) return;
    QString status = "launcher";
    QString activity;
    if (mRunner->IsRunning())
    {
        status = "game";
        QFile stateFile(mLiveDirectory + "/presence.json");
        if (stateFile.open(QIODevice::ReadOnly))
        {
            const QString reported = QJsonDocument::fromJson(stateFile.readAll()).object().value("activity").toString();
            if (QStringList{"battle", "tumble", "glide", "build"}.contains(reported))
            {
                status = "minigame";
                activity = reported;
            }
        }
    }
    QNetworkRequest request{QUrl("https://api.lcereborn.xyz/v1/presence")};
    request.setRawHeader("Authorization", QByteArray("Bearer ") + mLiveToken.toUtf8());
    request.setHeader(QNetworkRequest::ContentTypeHeader, "application/json");
    request.setTransferTimeout(10000);
    const QByteArray body = QJsonDocument(QJsonObject{{"status", status}, {"activity", activity}}).toJson(QJsonDocument::Compact);
    QNetworkReply* reply = mLiveNetwork->post(request, body);
    connect(reply, &QNetworkReply::finished, reply, &QObject::deleteLater);
}

void MainWindow::LoadLivePlayerFace(qint64 userId, QLabel* target)
{
    if (userId <= 0 || !target) return;
    const qint64 now = QDateTime::currentSecsSinceEpoch();
    if (mPlayerFaceFetchedAt.value(userId, 0) + 180 > now)
    {
        const QPixmap cached = mPlayerFaceCache.value(userId);
        if (!cached.isNull()) { target->setText(QString()); target->setPixmap(cached); }
        return;
    }
    if (mPlayerFacesPending.contains(userId)) return;

    mPlayerFacesPending.insert(userId);
    QNetworkRequest request{QUrl(QString("https://api.lcereborn.xyz/v1/users/%1/skin").arg(userId))};
    request.setTransferTimeout(8000);
    QNetworkReply* reply = mLiveNetwork->get(request);
    QPointer<QLabel> safeTarget(target);
    connect(reply, &QNetworkReply::finished, this, [this, reply, safeTarget, userId] {
        const int status = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        const QByteArray bytes = reply->readAll();
        reply->deleteLater();
        mPlayerFacesPending.remove(userId);
        mPlayerFaceFetchedAt.insert(userId, QDateTime::currentSecsSinceEpoch());

        QPixmap facePixmap;
        if (status == 200)
        {
            const QImage skin = QImage::fromData(bytes).convertToFormat(QImage::Format_ARGB32);
            if (!skin.isNull() && skin.width() >= 64 && skin.height() >= 16 && skin.width() % 64 == 0)
            {
                const int scale = skin.width() / 64;
                if (skin.height() >= 16 * scale)
                {
                    QImage face = skin.copy(8 * scale, 8 * scale, 8 * scale, 8 * scale);
                    QPainter painter(&face);
                    painter.drawImage(0, 0, skin.copy(40 * scale, 8 * scale, 8 * scale, 8 * scale));
                    painter.end();
                    facePixmap = QPixmap::fromImage(face.scaled(36, 36, Qt::IgnoreAspectRatio, Qt::FastTransformation));
                }
            }
        }
        mPlayerFaceCache.insert(userId, facePixmap);
        if (safeTarget && !facePixmap.isNull())
        {
            safeTarget->setText(QString());
            safeTarget->setPixmap(facePixmap);
        }
    });
}

void MainWindow::PollLiveFriendRequests()
{
    if (mLiveToken.isEmpty() || mFriendRequestsPollPending) return;
    mFriendRequestsPollPending = true;
    const QString session = mLiveToken;
    QNetworkRequest request{QUrl("https://api.lcereborn.xyz/v1/friends/requests")};
    request.setRawHeader("Authorization", QByteArray("Bearer ") + session.toUtf8());
    request.setTransferTimeout(10000);
    QNetworkReply* reply = mLiveNetwork->get(request);
    connect(reply, &QNetworkReply::finished, this, [this, reply, session] {
        mFriendRequestsPollPending = false;
        const int status = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        const QJsonArray incoming = QJsonDocument::fromJson(reply->readAll()).object().value("incoming").toArray();
        reply->deleteLater();
        if (status != 200 || session != mLiveToken) return;

        QSet<qint64> pendingIds;
        for (const QJsonValue& value : incoming)
        {
            const qint64 id = value.toObject().value("id").toVariant().toLongLong();
            if (id > 0) pendingIds.insert(id);
        }
        mSeenFriendRequests.intersect(pendingIds);
        if (mRunner->IsRunning() || mInvitePopup) return;
        for (const QJsonValue& value : incoming)
        {
            const QJsonObject entry = value.toObject();
            const qint64 id = entry.value("id").toVariant().toLongLong();
            const QString username = entry.value("username").toString();
            if (id <= 0 || username.isEmpty() || mSeenFriendRequests.contains(id)) continue;
            mSeenFriendRequests.insert(id);
            ShowLiveInvite(id, username, QString(), true);
            break;
        }
    });
}

void MainWindow::PollLiveInvites()
{
    if (mRunner->IsRunning() || mLiveToken.isEmpty() || mInvitePollPending || mInvitePopup) return;
    mInvitePollPending = true;
    const QString session = mLiveToken;
    QNetworkRequest request{QUrl("https://api.lcereborn.xyz/v1/game-invites")};
    request.setRawHeader("Authorization", QByteArray("Bearer ") + session.toUtf8());
    request.setTransferTimeout(10000);
    QNetworkReply* reply = mLiveNetwork->get(request);
    connect(reply, &QNetworkReply::finished, this, [this, reply, session] {
        mInvitePollPending = false;
        const int status = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        const QJsonArray invitations = QJsonDocument::fromJson(reply->readAll()).object().value("invitations").toArray();
        reply->deleteLater();
        if (status != 200 || session != mLiveToken || mInvitePopup) return;
        for (const QJsonValue& value : invitations)
        {
            const QJsonObject invite = value.toObject();
            const qint64 id = invite.value("owner_id").toVariant().toLongLong();
            const QString owner = invite.value("owner").toString();
            const QString key = QString::number(id) + ":" + invite.value("expires_at").toVariant().toString();
            if (id <= 0 || owner.isEmpty() || mSeenInvites.contains(key)) continue;
            mSeenInvites.insert(key);
            ShowLiveInvite(id, owner, invite.value("name").toString());
            break;
        }
    });
}

void MainWindow::ShowLiveInvite(qint64 ownerId, const QString& owner, const QString& world, bool friendRequest)
{
    QFrame* toast = new QFrame(nullptr, Qt::Tool | Qt::FramelessWindowHint | Qt::WindowStaysOnTopHint);
    toast->setAttribute(Qt::WA_DeleteOnClose);
    toast->setAttribute(Qt::WA_ShowWithoutActivating);
    toast->setAttribute(Qt::WA_TranslucentBackground);
    toast->setObjectName("liveInviteToast");
    toast->setFixedWidth(380);
    toast->setStyleSheet("QFrame#liveInviteToast { background:#36342f; border:2px solid #171614; border-radius:12px; }"
                         "QLabel { color:#e7e3d8; border:0; background:transparent; }"
                         "QLabel#liveInviteAvatar { background:#5a564e; border:2px solid #171614; border-radius:8px; "
                         "color:#f2e5c4; font-weight:bold; }");
    QVBoxLayout* layout = new QVBoxLayout(toast);
    layout->setContentsMargins(14, 12, 14, 12);
    layout->setSpacing(12);
    toast->setFont(QFont("Segoe UI", 10));
    auto* header = new QHBoxLayout;
    header->setSpacing(12);
    auto* avatar = new QLabel(owner.left(1).toUpper(), toast);
    avatar->setObjectName("liveInviteAvatar");
    avatar->setAlignment(Qt::AlignCenter);
    avatar->setFixedSize(48, 48);
    LoadLivePlayerFace(ownerId, avatar);
    auto* message = new QVBoxLayout;
    message->setSpacing(4);
    QLabel* title = new QLabel(friendRequest ? "Friend request" : "Game invitation", toast);
    title->setStyleSheet("font-weight:bold; font-size:16px; color:#f2e5c4; border:0;");
    QLabel* detail = new QLabel(friendRequest ? QString("%1 wants to be your friend").arg(owner)
                                             : QString("%1 invited you to %2").arg(owner, world.isEmpty() ? "their world" : world), toast);
    detail->setTextFormat(Qt::PlainText);
    detail->setWordWrap(true);
    message->addWidget(title);
    message->addWidget(detail);
    header->addWidget(avatar, 0, Qt::AlignTop);
    header->addLayout(message, 1);
    QHBoxLayout* actions = new QHBoxLayout;
    GameButton* accept = new GameButton("Accept", toast);
    GameButton* decline = new GameButton("Decline", toast);
    accept->SetPixelSize(15); decline->SetPixelSize(15);
    accept->SetReadableFont(false); decline->SetReadableFont(false);
    accept->SetPrimary(true);
    accept->setFixedHeight(36); decline->setFixedHeight(36);
    actions->addWidget(accept); actions->addWidget(decline);
    layout->addLayout(header);
    layout->addLayout(actions);
    if (friendRequest)
    {
        const QString session = mLiveToken;
        auto answer = [this, session, ownerId, toast, detail, accept, decline](bool allow) {
            if (session != mLiveToken || session.isEmpty()) { toast->close(); return; }
            accept->setEnabled(false);
            decline->setEnabled(false);
            const QString path = QString("/friends/requests/%1").arg(ownerId) + (allow ? "/accept" : "");
            QNetworkRequest request{QUrl("https://api.lcereborn.xyz/v1" + path)};
            request.setRawHeader("Authorization", QByteArray("Bearer ") + session.toUtf8());
            request.setHeader(QNetworkRequest::ContentTypeHeader, "application/json");
            request.setTransferTimeout(10000);
            QNetworkReply* reply = allow ? mLiveNetwork->post(request, QByteArray("{}"))
                                        : mLiveNetwork->deleteResource(request);
            QPointer<QWidget> safeToast = toast;
            QPointer<QLabel> safeDetail = detail;
            QPointer<GameButton> safeAccept = accept, safeDecline = decline;
            connect(reply, &QNetworkReply::finished, this, [this, reply, session, safeToast, safeDetail, safeAccept, safeDecline] {
                const int status = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
                reply->deleteLater();
                if (session != mLiveToken) return;
                if ((status >= 200 && status < 300) || status == 404)
                {
                    if (safeToast) safeToast->close();
                    PollLiveFriendRequests();
                }
                else
                {
                    if (safeDetail) safeDetail->setText("Could not update the request. Please try again.");
                    if (safeAccept) safeAccept->setEnabled(true);
                    if (safeDecline) safeDecline->setEnabled(true);
                }
            });
        };
        connect(accept, &GameButton::clicked, this, [answer] { answer(true); });
        connect(decline, &GameButton::clicked, this, [answer] { answer(false); });
    }
    else
    {
        connect(accept, &GameButton::clicked, this, [this, toast, title, detail, accept, decline, owner] {
            const bool running = mRunner->IsRunning();
            AcceptLiveInvite(owner);
            if (!running) { toast->close(); return; }
            title->setText("Connecting");
            detail->setText("If you are in a world, return to the main menu to join.");
            accept->hide(); decline->hide();
            QTimer::singleShot(5000, toast, &QWidget::close);
        });
        connect(decline, &GameButton::clicked, this, [this, toast, ownerId] {
            toast->close();
            QNetworkRequest request{QUrl(QString("https://api.lcereborn.xyz/v1/game-invites/%1").arg(ownerId))};
            request.setRawHeader("Authorization", QByteArray("Bearer ") + mLiveToken.toUtf8());
            request.setTransferTimeout(10000);
            QNetworkReply* reply = mLiveNetwork->deleteResource(request);
            connect(reply, &QNetworkReply::finished, reply, &QObject::deleteLater);
        });
    }
    mInvitePopup = toast;
    toast->adjustSize();
    QPoint destination = toast->pos();
    if (QScreen* screen = QGuiApplication::primaryScreen())
    {
        const QRect available = screen->availableGeometry();
        destination = QPoint(available.right() - toast->width() - 16, available.bottom() - toast->height() - 16);
        toast->move(available.right() + 4, destination.y());
    }
    PlayLiveInviteSound(this);
    toast->show();
    toast->raise();
    QPropertyAnimation* animation = new QPropertyAnimation(toast, "pos", toast);
    animation->setDuration(400);
    animation->setEasingCurve(QEasingCurve::OutCubic);
    animation->setStartValue(toast->pos());
    animation->setEndValue(destination);
    animation->start(QAbstractAnimation::DeleteWhenStopped);
}

void MainWindow::JoinLiveWorld(qint64 ownerId)
{
    if (ownerId <= 0 || ownerId > 9007199254740991LL) return;
    showNormal(); raise(); activateWindow();
    ShowPage(NewsPage);
    ++mLiveJoinGeneration;
    mPendingLiveJoinOwner.clear();
    mPendingLiveJoinId = ownerId;
    ContinueLiveJoin();
}

void MainWindow::ContinueLiveJoin()
{
    if (!mPendingLiveJoinId || mLiveSessionRestoring || mLiveJoinRequestPending) return;
    if (mLiveToken.isEmpty()) {
        SetStatus("Sign in to LCE Live to continue joining this world.", GameColours::kWarning);
        if (mLiveButton->isEnabled()) LiveAccount();
        return;
    }
    const qint64 ownerId = mPendingLiveJoinId;
    if (ownerId == mLiveUserId) {
        mPendingLiveJoinId = 0;
        SetStatus("This is your own world.", GameColours::kWarning);
        return;
    }
    mLiveJoinRequestPending = true;
    const QString session = mLiveToken;
    QNetworkRequest request{QUrl("https://api.lcereborn.xyz/v1/servers")};
    request.setRawHeader("Authorization", QByteArray("Bearer ") + session.toUtf8());
    request.setTransferTimeout(10000);
    QNetworkReply* reply = mLiveNetwork->get(request);
    connect(reply, &QNetworkReply::finished, this, [this, reply, session, ownerId] {
        const int status = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        const QJsonArray worlds = QJsonDocument::fromJson(reply->readAll()).object().value("servers").toArray();
        reply->deleteLater();
        mLiveJoinRequestPending = false;
        if (session != mLiveToken || ownerId != mPendingLiveJoinId) { ContinueLiveJoin(); return; }
        if (status == 401) {
            mLiveToken.clear(); mLiveName.clear(); mLiveUserId = 0;
            SaveLiveToken(QString());
            mLiveButton->setText("Live Sign In");
            ContinueLiveJoin();
            return;
        }
        if (status != 200) {
            mPendingLiveJoinId = 0;
            mLog->AddLauncherMessage(LogLevel::Warn, "Could not check access to the Live world.");
            QMessageBox::warning(this, "LCE Live", "Could not check access to this world. Check your connection and Live sign-in.");
            return;
        }
        for (const auto& value : worlds) {
            const QJsonObject world = value.toObject();
            if (world.value("owner_id").toVariant().toLongLong() == ownerId
                && !world.value("owner").toString().isEmpty()
                && (world.value("direct").isObject() || world.value("relay").isObject())) {
                mPendingLiveJoinId = 0;
                AcceptLiveInvite(world.value("owner").toString());
                return;
            }
        }
        mPendingLiveJoinId = 0;
        SetStatus("This world is no longer available or this account cannot join it.", GameColours::kWarning);
        QMessageBox::information(this, "LCE Live", "This world is no longer available, or this account does not have permission to join it.");
    });
}

void MainWindow::AcceptLiveInvite(const QString& owner)
{
    if (mLiveToken.isEmpty()) return;
    if (!mRunner->IsRunning()) {
        const QString problem = GameRunner::CheckGameReady();
        if (!problem.isEmpty()) { QMessageBox::information(this, "LCE Live", problem); return; }
        if (!mStore.Selected()) { QMessageBox::information(this, "LCE Live", "Choose a game profile before joining."); return; }
    }
    mPendingLiveJoinOwner = owner;
    if (mRunner->IsRunning()) {
        mLog->AddLauncherMessage(LogLevel::Info, "Joining " + owner + ". Return to the game's main menu to connect.");
        WaitForLiveJoin(owner);
    } else Play();
}

void MainWindow::WaitForLiveJoin(const QString& owner, int attempt, quint64 generation)
{
    if (generation == 0) generation = ++mLiveJoinGeneration;
    if (generation != mLiveJoinGeneration || mLiveToken.isEmpty()) return;
    if (!mRunner->IsRunning() || mLiveDirectory.isEmpty()) return;
    QFile file(mLiveDirectory + "/directory.json");
    if (file.open(QIODevice::ReadOnly))
    {
        const QJsonArray servers = QJsonDocument::fromJson(file.readAll()).array();
        for (const QJsonValue& value : servers)
        {
            const QJsonObject server = value.toObject();
            const int port = server.value("port").toInt();
            if (server.value("owner").toString().compare(owner, Qt::CaseInsensitive) != 0 || port < 1 || port > 65535) continue;
            QSaveFile command(mLiveDirectory + "/join.txt");
            if (command.open(QIODevice::WriteOnly) && command.write(QByteArray::number(port)) > 0 && command.commit()) {
                mPendingLiveJoinOwner.clear();
                mLog->AddLauncherMessage(LogLevel::Info, "Live join queued for " + owner + ". Return to the main menu if a world is open.");
                return;
            }
            break;
        }
    }
    if (attempt < 60) QTimer::singleShot(1000, this, [this, owner, attempt, generation] { WaitForLiveJoin(owner, attempt + 1, generation); });
    else {
        mPendingLiveJoinOwner.clear();
        QMessageBox::warning(this, "LCE Live", QString("%1's world is unavailable. Try the game's Join screen.").arg(owner));
    }
}

void MainWindow::resizeEvent(QResizeEvent* event)
{
    QMainWindow::resizeEvent(event);
    if (mShellLayout == nullptr)
        return;
    const int sides = qMax(16, width() * 60 / 1280);
    mShellLayout->setContentsMargins(sides, qMax(12, height() * 22 / 720), sides, qMax(12, height() * 16 / 720));
}

void MainWindow::ShowProfileMenu()
{
    auto* popup = new ProfilePopup(mStore, this);
    connect(popup, &ProfilePopup::ProfileChosen, this, [this](const QString& id) {
        mStore.Select(id);
        SaveProfiles();
    });
    connect(popup, &ProfilePopup::NewRequested, this,
            [this] { ProfileDialog::Run(this, mStore, mStore.MakeNew(ProfileStore::DefaultUsername()), true); });
    connect(popup, &ProfilePopup::EditRequested, this, [this] {
        if (const Profile* profile = mStore.Selected())
            ProfileDialog::Run(this, mStore, *profile, false);
    });
    connect(popup, &ProfilePopup::ManageRequested, this, [this] { ShowPage(ProfilesPage); });
    popup->ShowAbove(mProfileButton);
}

void MainWindow::RefreshProfiles()
{
    if (const Profile* profile = mStore.Selected())
    {
        // Keep the world's owner fixed while a game is running.
        if (!mRunner->IsRunning() && !mGameLaunchPending) {
            const auto* account = profile->live ? mStore.Accounts().Find(profile->accountId) : nullptr;
            const QString next = account && account->ready ? account->token : QString();
            if (next != mLiveToken) {
                mSeenInvites.clear(); mSeenFriendRequests.clear();
                ++mLiveJoinGeneration;
                if (!next.isEmpty())
                    QTimer::singleShot(0, this, [this] { RefreshLiveCosmetics(); });
            }
            mLiveToken = next;
            mLiveName = account ? account->name : QString();
            mLiveUserId = account ? account->id.toLongLong() : 0;
        }
        mLiveButton->setText("Live Accounts");
        const auto* shown = profile->live ? mStore.Accounts().Find(profile->accountId) : nullptr;
        mProfileButton->setText(shown ? shown->name : profile->username);
        mProfileButton->SetSubtitle(QString());
        mProfileButton->SetIcon(Skins::FaceFor(*profile, kSlotIconSize), true);
        mProfileButton->setToolTip(QString("Playing as %1 with the profile %2").arg(profile->username, profile->name));
        mLog->SetLogsFolder(ProfileStore::GameDirFor(*profile) + "/logs");
    }
    RefreshStatus();
}

void MainWindow::SetStatus(const QString& text, const QColor& colour)
{
    mStatus->SetText(text);
    mStatus->SetColour(colour);
    mStatus->setToolTip(text);
}

void MainWindow::RefreshStatus()
{
    const Profile* profile = mStore.Selected();
    const QString who = profile != nullptr ? QString("Play as %1").arg(mLiveName.isEmpty() ? profile->username : mLiveName) : QString();
    mTabs->SetMarked(LogPage, mRunner->IsRunning());
    if (mRunner->IsRunning())
    {
        mPlay->setEnabled(false);
        mPlay->SetLabels("Playing", "The game is running");
        SetStatus("The game is running. Its output is in the Game Log.", GameColours::kText);
        return;
    }
    const QString problem = GameRunner::CheckGameReady();
    if (!problem.isEmpty())
    {
        mPlay->setEnabled(false);
        mPlay->SetLabels("Play", problem);
        SetStatus(problem, GameColours::kWarning);
        return;
    }
    mPlay->setEnabled(true);
    mPlay->SetLabels("Play", who);
    SetStatus("Ready to play", GameColours::kReady);
}

void MainWindow::Play()
{
    if (mGameLaunchPending || mRunner->IsRunning()) return;
    const Profile* selected = mStore.Selected();
    if (!selected) return;
    const auto* account = mStore.Accounts().Find(selected->accountId);
    if (selected->live && (!account || !account->ready)) {
        QMessageBox::warning(this, "LCE Live", "This profile requires a verified Live session. Sign in again in its settings.");
        return;
    }
    if (mLiveToken.isEmpty()) { StartGame(); return; }
    mGameLaunchPending = true;
    mPlay->setEnabled(false);
    const QString session = mLiveToken;
    const QString initiatingProfile = selected->id;
    RefreshLiveCosmetics([this, session, initiatingProfile] {
        mGameLaunchPending = false;
        mPlay->setEnabled(true);
        if (session != mLiveToken || mStore.SelectedId() != initiatingProfile) {
            mPendingLiveJoinOwner.clear(); RefreshProfiles(); return;
        }
        StartGame();
    });
}

void MainWindow::StartGame()
{
    const QString problem = GameRunner::CheckGameReady();
    if (!problem.isEmpty())
    {
        mLog->AddLauncherMessage(LogLevel::Warn, problem);
        RefreshStatus();
        return;
    }
    const Profile* profile = mStore.Selected();
    if (profile == nullptr)
        return;

    Profile activeProfile = *profile;
    if (!mLiveName.isEmpty())
        activeProfile.username = mLiveName;
    if (!mLiveToken.isEmpty() && mLiveUserId > 0)
        activeProfile.uuid = LiveAccounts::PlayerUuid(QString::number(mLiveUserId));
    QString liveSkinPath, liveCapePath;
    const QString packsDir = ProfileStore::GameDirFor(activeProfile) + "/packs";
    // Remove the old process-wide cosmetic pack; account packs are generated below.
    QFile::remove(packsDir + "/LCE-Live-Cosmetics.pck");
    mLog->AddLauncherMessage(LogLevel::Info, QString("Starting the game as %1 with the profile %2.")
                                                 .arg(activeProfile.username, activeProfile.name));
    QString error;
    QString liveDirectory;
    QString androidLiveToken;
    bool needsBridge = activeProfile.live;
    for (const auto& saved : mStore.Profiles()) {
        const auto* account = saved.live ? mStore.Accounts().Find(saved.accountId) : nullptr;
        needsBridge = needsBridge || (account && account->ready);
    }
    if (needsBridge)
    {
#if defined(Q_OS_ANDROID)
        liveDirectory = LauncherPaths::DataDir() + "/live";
        QDir().mkpath(liveDirectory);
        mLiveDirectory = liveDirectory;
        QFile::copy(QDir(LauncherPaths::ResourcesDir()).filePath("xbox-360-achievement-sound.mp3"),
                    QDir(liveDirectory).filePath("xbox-360-achievement-sound.mp3"));
        mGameAccountIds.clear();
        mRevokedGameAccounts.clear();
        for (const auto& record : mStore.Accounts().Records())
        {
            const QString uuid = LiveAccounts::PlayerUuid(record.id);
            const QString accountDir = liveDirectory + "/accounts/" + uuid;
            QDir().mkpath(accountDir);
            QSaveFile authState(accountDir + "/auth.state");
            if (authState.open(QIODevice::WriteOnly))
            {
                authState.write(record.ready ? "ready\n" : "expired\n");
                authState.commit();
            }
            if (record.ready)
            {
                mGameAccountIds.insert(record.id);
                const QString cosmeticDir = LauncherPaths::DataDir() + "/live/cosmetics/" + record.id;
                QFile skinFile(cosmeticDir + "/skin.png");
                QFile capeFile(cosmeticDir + "/cape.png");
                const QByteArray skinData = skinFile.open(QIODevice::ReadOnly) ? skinFile.readAll() : QByteArray();
                const QByteArray capeData = capeFile.open(QIODevice::ReadOnly) ? capeFile.readAll() : QByteArray();
                if (!skinData.isEmpty())
                {
                    QSaveFile outSkin(accountDir + "/skin.png");
                    if (outSkin.open(QIODevice::WriteOnly)) { outSkin.write(skinData); outSkin.commit(); }
                }
                if (!capeData.isEmpty())
                {
                    QSaveFile outCape(accountDir + "/cape.png");
                    if (outCape.open(QIODevice::WriteOnly)) { outCape.write(capeData); outCape.commit(); }
                }
                const QByteArray pack = BuildLiveCosmeticPck(record.id.toLongLong(), record.name, skinData, capeData);
                if (!pack.isEmpty() && QDir().mkpath(packsDir))
                {
                    QSaveFile output(packsDir + "/LCE-Live-Cosmetics-" + record.id + ".pck");
                    if (output.open(QIODevice::WriteOnly)) { output.write(pack); output.commit(); }
                }
                if (activeProfile.live && record.id == activeProfile.accountId)
                {
                    if (!skinData.isEmpty()) liveSkinPath = accountDir + "/skin.png";
                    if (!capeData.isEmpty()) liveCapePath = accountDir + "/cape.png";
                }
            }
        }
        QJsonArray profiles;
        for (const Profile& saved : mStore.Profiles())
        {
            const auto* account = saved.live ? mStore.Accounts().Find(saved.accountId) : nullptr;
            profiles.append(QJsonObject{{"id", saved.id}, {"name", saved.name},
                {"username", account ? account->name : saved.username}, {"offlineUuid", saved.uuid},
                {"uuid", account ? LiveAccounts::PlayerUuid(account->id) : saved.uuid},
                {"mode", saved.live ? "live" : "offline"}, {"accountId", saved.accountId},
                {"available", !saved.live || (account && account->ready)}});
        }
        QSaveFile manifest(liveDirectory + "/profiles.json");
        if (!manifest.open(QIODevice::WriteOnly)
            || manifest.write(QJsonDocument(QJsonObject{{"profiles", profiles}}).toJson()) < 0 || !manifest.commit())
        {
            QMessageBox::warning(this, "Profiles", "Could not prepare player profiles.");
            return;
        }
        if (activeProfile.live)
        {
            if (const auto* account = mStore.Accounts().Find(activeProfile.accountId))
            {
                androidLiveToken = account->token;
                activeProfile.uuid = LiveAccounts::PlayerUuid(account->id);
                activeProfile.username = account->name;
            }
        }
#else
        if (mLiveBridge && mLiveBridge->state() != QProcess::NotRunning)
        {
            QMessageBox::warning(this, "Live", "The previous Live session is still closing. Try again in a moment.");
            return;
        }
        const QString livePath = QCoreApplication::applicationDirPath() + "/live";
        QString node = livePath + "/node";
#ifdef Q_OS_WIN
        node += ".exe";
#endif
        if (!QFileInfo::exists(node)) node = QStandardPaths::findExecutable("node");
#if defined(Q_OS_LINUX) || defined(Q_OS_MACOS)
        if (node.isEmpty()) node = QStandardPaths::findExecutable("nodejs");
#endif
        const QString script = livePath + "/game-session.js";
        if (node.isEmpty() || !QFileInfo::exists(script))
        {
            QMessageBox::warning(this, "Live", "Live networking files are missing. Reinstall the Live client.");
            return;
        }
        QTemporaryDir* directory = new QTemporaryDir(QDir::tempPath() + "/lcereborn-live-XXXXXX");
        if (!directory->isValid())
        {
            delete directory;
            QMessageBox::warning(this, "Live", "Could not create a temporary Live session.");
            return;
        }
        liveDirectory = directory->path();
        mLiveDirectory = liveDirectory;
        QFile::copy(QDir(QCoreApplication::applicationDirPath()).filePath(
                        "resources/xbox-360-achievement-sound.mp3"),
                    QDir(liveDirectory).filePath("xbox-360-achievement-sound.mp3"));
        QProcess* bridge = new QProcess(this);
        mLiveBridge = bridge;
        connect(bridge, &QProcess::readyReadStandardError, this, [this, bridge] {
            const QString message = QString::fromUtf8(bridge->readAllStandardError()).trimmed();
            if (!message.isEmpty()) mLog->AddLauncherMessage(LogLevel::Warn, message);
        });
        connect(bridge, &QProcess::finished, this, [this, bridge, directory](int, QProcess::ExitStatus) {
            if (mLiveBridge == bridge) { mLiveBridge = nullptr; mLiveDirectory.clear(); }
            delete directory;
            bridge->deleteLater();
        });
        bridge->setProgram(node);
        bridge->setArguments(QStringList() << script);
        bridge->start();
        if (!bridge->waitForStarted(5000))
        {
            mLiveBridge = nullptr;
            mLiveDirectory.clear();
            delete directory;
            bridge->deleteLater();
            QMessageBox::warning(this, "Live", "Could not start Live networking.");
            return;
        }
        QJsonArray accounts;
        mGameAccountIds.clear(); mRevokedGameAccounts.clear();
        for (const auto& record : mStore.Accounts().Records()) {
            if (!record.ready) continue;
            bool referenced = false;
            for (const auto& saved : mStore.Profiles())
                referenced = referenced || (saved.live && saved.accountId == record.id);
            if (!referenced) continue;
            mGameAccountIds.insert(record.id);
            const QString uuid = LiveAccounts::PlayerUuid(record.id);
            QDir().mkpath(liveDirectory + "/accounts/" + uuid);
            accounts.append(QJsonObject{{"id", record.id}, {"uuid", uuid}, {"token", record.token},
                {"username", record.name}, {"directory", liveDirectory + "/accounts/" + uuid},
                {"owner", activeProfile.live && record.id == activeProfile.accountId}});
        }
        QJsonArray profiles;
        for (const Profile& saved : mStore.Profiles()) {
            const auto* account = saved.live ? mStore.Accounts().Find(saved.accountId) : nullptr;
            profiles.append(QJsonObject{{"id", saved.id}, {"name", saved.name},
                {"username", account ? account->name : saved.username}, {"offlineUuid", saved.uuid},
                {"uuid", account ? LiveAccounts::PlayerUuid(account->id) : saved.uuid},
                {"mode", saved.live ? "live" : "offline"}, {"accountId", saved.accountId},
                {"available", !saved.live || (account && account->ready)}});
        }
        QSaveFile manifest(liveDirectory + "/profiles.json");
        if (!manifest.open(QIODevice::WriteOnly)
            || manifest.write(QJsonDocument(QJsonObject{{"profiles", profiles}}).toJson()) < 0 || !manifest.commit()) {
            bridge->closeWriteChannel();
            QMessageBox::warning(this, "Profiles", "Could not prepare player profiles.");
            return;
        }
        const QJsonObject init{{"apiUrl", "https://api.lcereborn.xyz"},
                               {"accounts", accounts}, {"directory", liveDirectory}};
        bridge->write(QJsonDocument(init).toJson(QJsonDocument::Compact) + '\n');
        if (!bridge->waitForReadyRead(15000) || bridge->readAllStandardOutput().trimmed() != "ready") {
            bridge->closeWriteChannel();
            QMessageBox::warning(this, "LCE Live", "Could not verify account sessions. Sign in again or check your connection.");
            return;
        }
        // A separate pack preserves model flags (including slim arms) for each account.
        for (const auto& value : accounts) {
            const auto account = value.toObject();
            const QString directoryPath = account.value("directory").toString();
            QFile skin(directoryPath + "/skin.png"), cape(directoryPath + "/cape.png");
            const QByteArray skinData = skin.open(QIODevice::ReadOnly) ? skin.readAll() : QByteArray();
            const QByteArray capeData = cape.open(QIODevice::ReadOnly) ? cape.readAll() : QByteArray();
            const QString id = account.value("id").toString();
            const QByteArray pack = BuildLiveCosmeticPck(id.toLongLong(), account.value("username").toString(),
                                                        skinData, capeData);
            if (!pack.isEmpty() && QDir().mkpath(packsDir)) {
                QSaveFile output(packsDir + "/LCE-Live-Cosmetics-" + id + ".pck");
                if (output.open(QIODevice::WriteOnly)) { output.write(pack); output.commit(); }
            }
        }
        QTimer* inviteTimer = new QTimer(bridge);
        inviteTimer->setInterval(1000);
        const QString worldAccountId = activeProfile.live ? activeProfile.accountId : QString();
        const auto* worldAccount = mStore.Accounts().Find(worldAccountId);
        const QString worldToken = worldAccount ? worldAccount->token : QString();
        const auto ownerSessionValid = [this, worldAccountId, worldToken] {
            const auto* account = mStore.Accounts().Find(worldAccountId);
            return !worldToken.isEmpty() && account && account->ready && account->token == worldToken
                && !mRevokedGameAccounts.contains(worldAccountId);
        };
        connect(inviteTimer, &QTimer::timeout, this, [this, inviteTimer, liveDirectory, worldToken, ownerSessionValid] {
            const QString inviteFile = liveDirectory + "/invite.txt";
            if (inviteTimer->property("busy").toBool() || !QFile::exists(inviteFile)) return;
            QFile::remove(inviteFile);
            if (!ownerSessionValid()) return;
            inviteTimer->setProperty("busy", true);
            QNetworkRequest request{QUrl("https://api.lcereborn.xyz/v1/friends")};
            request.setRawHeader("Authorization", QByteArray("Bearer ") + worldToken.toUtf8());
            request.setTransferTimeout(10000);
            QNetworkReply* reply = mLiveNetwork->get(request);
            QPointer<QTimer> safeTimer(inviteTimer);
            connect(reply, &QNetworkReply::finished, this, [this, reply, safeTimer, worldToken, ownerSessionValid] {
                const int status = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
                const QJsonArray friends = QJsonDocument::fromJson(reply->readAll()).object().value("friends").toArray();
                reply->deleteLater();
                if (!safeTimer) return;
                if (!ownerSessionValid()) { safeTimer->setProperty("busy", false); return; }
                QStringList names;
                for (const QJsonValue& value : friends) names << value.toObject().value("username").toString();
                names.removeAll(QString());
                if (status != 200 || names.isEmpty())
                {
                    safeTimer->setProperty("busy", false);
                    QMessageBox::information(this, "LCE Live", status == 200 ? "You have no friends to invite." : "Could not load your friends.");
                    return;
                }
                bool accepted = false;
                const QString name = QInputDialog::getItem(this, "LCE Live", "Invite a friend to your world:", names,
                                                           0, false, &accepted, Qt::WindowStaysOnTopHint);
                if (!safeTimer) return;
                safeTimer->setProperty("busy", false);
                if (!accepted || name.isEmpty() || !ownerSessionValid()) return;
                QNetworkRequest invite{QUrl("https://api.lcereborn.xyz/v1/servers/mine/invites")};
                invite.setRawHeader("Authorization", QByteArray("Bearer ") + worldToken.toUtf8());
                invite.setHeader(QNetworkRequest::ContentTypeHeader, "application/json");
                invite.setTransferTimeout(10000);
                QNetworkReply* sent = mLiveNetwork->post(invite, QJsonDocument(QJsonObject{{"username", name}}).toJson(QJsonDocument::Compact));
                connect(sent, &QNetworkReply::finished, this, [this, sent, name] {
                    const int status = sent->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
                    sent->deleteLater();
                    QMessageBox::information(this, "LCE Live", status == 201
                        ? QString("Invitation sent to %1.").arg(name) : QString("Could not send the invitation. Check that your online world is open."));
                });
            });
        });
        inviteTimer->start();
#endif
    }
    // An AppImage's files go away when the launcher exits, so there the launcher waits hidden for the game instead.
#if !defined(Q_OS_ANDROID)
    if (profile->afterLaunch == AfterLaunch::Close && !LauncherPaths::RunsFromAppImage() && liveDirectory.isEmpty())
    {
        if (!mRunner->StartDetached(activeProfile, &error))
        {
            mLog->AddLauncherMessage(LogLevel::Error, error);
            QMessageBox::warning(this, "Play", error);
            return;
        }
        close();
        return;
    }
#endif
    ShowPage(LogPage);
    if (!mRunner->Start(activeProfile, &error, liveDirectory,
                        mLiveUserId > 0 ? QString::number(mLiveUserId) : QString(), liveSkinPath, liveCapePath,
                        androidLiveToken))
    {
        if (mLiveBridge) mLiveBridge->closeWriteChannel();
        mLog->AddLauncherMessage(LogLevel::Error, error);
        QMessageBox::warning(this, "Play", error);
        RefreshStatus();
    }
}

void MainWindow::OnGameStarted()
{
    if (!mPendingLiveJoinOwner.isEmpty()) WaitForLiveJoin(mPendingLiveJoinOwner);
    RefreshStatus();
#if !defined(Q_OS_ANDROID)
    const Profile* profile = mStore.Selected();
    if (profile != nullptr && (profile->afterLaunch == AfterLaunch::Hide || profile->afterLaunch == AfterLaunch::Close))
    {
        mHiddenForGame = true;
        mCloseAfterGame = profile->afterLaunch == AfterLaunch::Close && !mTrayIcon;
        hide();
    }
#endif
}

void MainWindow::OnGameFinished(int exitCode, bool crashed)
{
    ++mLiveJoinGeneration;
    mPendingLiveJoinOwner.clear();
    if (mLiveBridge) mLiveBridge->closeWriteChannel();
    if (crashed || exitCode != 0)
    {
        QString code = QString::number(exitCode);
#ifdef Q_OS_WIN
        code += QString(" / 0x%1").arg(QString::number(static_cast<quint32>(exitCode), 16)
                                          .toUpper().rightJustified(8, QLatin1Char('0')));
#endif
        mLog->AddLauncherMessage(LogLevel::Error,
                                crashed ? QString("The game crashed (exit code %1).").arg(code)
                                        : QString("The game exited with code %1.").arg(code));
    }
    else
        mLog->AddLauncherMessage(LogLevel::Info, "The game closed.");
    if (mCloseAfterGame && !crashed && exitCode == 0)
    {
        if (mLiveBridge && mLiveBridge->state() != QProcess::NotRunning)
        {
            connect(mLiveBridge, &QProcess::finished, qApp, &QApplication::quit);
            QTimer::singleShot(12000, qApp, &QApplication::quit);
        }
        else QApplication::quit();
        return;
    }
    mCloseAfterGame = false;
    if (mHiddenForGame)
    {
        mHiddenForGame = false;
        show();
        raise();
        activateWindow();
    }
    if (crashed || exitCode != 0)
        ShowPage(LogPage);
    mStore.NotifySkinsChanged();
}

void MainWindow::OnImported()
{
    GameArt::Reload();
    QApplication::setFont(GameFont(16));
    for (QWidget* widget : QApplication::allWidgets())
    {
        QEvent fontChange(QEvent::ApplicationFontChange);
        QCoreApplication::sendEvent(widget, &fontChange);
        widget->updateGeometry();
    }
    mPanorama->Reload();
    mNews->Refresh();
    mStore.NotifySkinsChanged();
    mRoot->setCurrentIndex(1);
    QSettings(LauncherPaths::SettingsFile(), QSettings::IniFormat).setValue("notices/packsFolder", true);
    update();
}

void MainWindow::ShowPacksNotice()
{
    QSettings(LauncherPaths::SettingsFile(), QSettings::IniFormat).setValue("notices/packsFolder", true);
    QMessageBox notice(QMessageBox::Information, "Packs",
                       "DLC and skin packs in your imported game content load automatically. If a pack is not "
                       "included there, you can add it from the Packs folder.\n\n"
                       "Copy the pack folder from content/WiiU/DLC or content/WiiU/CU/DLC in your update 688 dump "
                       "into the packs folder, and it loads the next time you play.",
                       QMessageBox::NoButton, this);
    QPushButton* open = notice.addButton("Open Packs Folder", QMessageBox::ActionRole);
    notice.addButton(QMessageBox::Ok);
    notice.exec();
    const Profile* profile = mStore.Selected();
    if (notice.clickedButton() != open || profile == nullptr)
        return;
    const QString folder = ProfileStore::GameDirFor(*profile) + "/packs";
    QDir().mkpath(folder);
    QDesktopServices::openUrl(QUrl::fromLocalFile(folder));
}

void MainWindow::SaveProfiles()
{
    QString error;
    if (!mStore.Save(&error))
        mLog->AddLauncherMessage(LogLevel::Error, error);
}

void MainWindow::closeEvent(QCloseEvent* event)
{
    if (!mQuitRequested && mTrayIcon && mTrayIcon->isVisible())
    {
        QSettings settings(LauncherPaths::SettingsFile(), QSettings::IniFormat);
        settings.setValue("window/geometry", saveGeometry());
        settings.setValue("window/page", mPages->currentIndex());
        hide();
        event->ignore();
        return;
    }
    if (mRunner->IsRunning())
    {
        const auto answer = QMessageBox::question(
            this, "Close the Launcher", "The game is still running. Closing the launcher closes the game too. Close both?");
        if (answer != QMessageBox::Yes)
        {
            event->ignore();
            return;
        }
        mRunner->Stop();
    }
    if (mSetup->IsBusy())
    {
        const auto answer = QMessageBox::question(
            this, "Close the Launcher", "Game setup is still in progress. Stop and close the launcher?");
        if (answer != QMessageBox::Yes)
        {
            event->ignore();
            return;
        }
    }
    QSettings settings(LauncherPaths::SettingsFile(), QSettings::IniFormat);
    settings.setValue("window/geometry", saveGeometry());
    settings.setValue("window/page", mPages->currentIndex());
    mLog->SaveSettings();
    SaveProfiles();
    event->accept();
}
