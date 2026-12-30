# ImFile-java

Total Commander처럼 좌우 두 개의 파일 창을 쓰는 파일 관리자입니다. Java 25와 SWT로 만들었습니다. C++/Qt로 만든 [ImFile](../ImFile/README.md)과 기본 기능과 단축키가 같고, 압축파일을 폴더처럼 열어 볼 수 있습니다.

## 내려받기

실행하려면 Java 25 이상이 필요합니다.

- **릴리스**: [Releases](https://github.com/nicemoo/ImFile-java/releases)에서 `imfile-linux.jar` 또는 `imfile-windows.jar`를 받습니다.
- **최신 빌드**: [Actions](https://github.com/nicemoo/ImFile-java/actions/workflows/build.yml)에서 실행 결과를 열고 아래쪽 Artifacts에서 받습니다. GitHub에 로그인해야 하며 90일 뒤에 지워집니다.

새 릴리스는 `pom.xml`의 `<version>`을 고쳐 커밋한 뒤 같은 번호의 태그를 올리면 자동으로 만들어집니다.

```bash
git tag v0.3.0
git push origin master v0.3.0
```

## 빌드와 실행

준비물: JDK 25 이상, Maven 3.6.3 이상(64비트 Linux 또는 Windows)

```bash
mvn package
java -jar target/imfile-linux.jar
```

Windows에서는 `target\imfile-windows.jar`가 만들어집니다. 콘솔 창 없이 실행하려면 `javaw -jar`를 씁니다.

SWT는 운영체제마다 다른 라이브러리를 쓰므로 JAR도 운영체제별로 만듭니다. 다른 운영체제용도 한 PC에서 만들 수 있습니다.

```bash
mvn package -DskipTests -Dtarget=windows   # Linux에서 Windows용 만들기
mvn package -DskipTests -Dtarget=linux     # Windows에서 Linux용 만들기
```

### Java 없이 실행되는 프로그램 만들기

실행할 운영체제에서 JAR를 만든 뒤 실행합니다. 결과는 `dist/ImFile` 폴더입니다. Windows에서는 `imfile-linux.jar`를 `imfile-windows.jar`로 바꾸고 한 줄로 입력하세요.

```bash
mkdir -p target/app && cp target/imfile-linux.jar target/app/
jpackage --type app-image --name ImFile --input target/app --main-jar imfile-linux.jar \
  --add-modules java.base,jdk.charsets --java-options --enable-native-access=ALL-UNNAMED --dest dist
```

### 테스트

```bash
mvn test                                          # 화면이 필요 없는 테스트
GDK_BACKEND=x11 xvfb-run -a mvn test -Pui-tests   # 창을 띄우는 테스트까지(Linux, 가상 화면)
```

Windows에서는 `mvn test -Pui-tests`로 실행하며, 시험하는 동안 창이 잠깐씩 나타납니다.

## 단축키

| 키 | 동작 |
|---|---|
| Tab | 반대쪽 창으로 전환 |
| Ctrl+T / Ctrl+W | 새 탭 / 탭 닫기 |
| Ctrl+Tab / Ctrl+Shift+Tab | 다음 탭 / 이전 탭 |
| Ctrl+↑ | 커서의 폴더를 새 탭으로 열기 |
| Enter / Backspace | 열기 / 상위 폴더 |
| Insert, Shift+↑↓ | 선택 표시하고 다음 항목으로 |
| Space, Ctrl+클릭 | 선택 표시 켜기/끄기 |
| Shift+클릭 | 범위 선택 |
| Ctrl+A / Ctrl+I | 모두 선택 / 반전 |
| Esc, Ctrl+D | 선택 해제(압축파일 안에서 선택한 것이 없으면 Esc로 나가기) |
| F2, Shift+F6 | 이름 바꾸기 |
| F3 / F4 | 보기 / 편집 |
| F5 / F6 | 반대쪽 창으로 복사 / 이동 |
| F7 | 새 폴더 |
| 오른쪽 버튼 메뉴 → 터미널 열기 | 커서가 폴더에 있으면 그 폴더, 아니면 현재 폴더에서 터미널 열기 |
| F8, Delete | 휴지통으로 이동 |
| Shift+Delete, Shift+F8 | 완전히 삭제 |
| Ctrl+R / Ctrl+H | 새로 고침 / 숨김 파일 표시 |
| Ctrl+L | 경로 입력(Esc로 취소) |
| Ctrl+U / Ctrl+E | 좌우 폴더 바꾸기 / 반대쪽을 같은 폴더로 |
| Ctrl+Q | 종료 |

파일과 폴더는 마우스로 끌어서 **이동**하고, **Shift를 누른 채** 끌면 **복사**합니다. 끄는 동안 포인터 옆에 `Move` 또는 `Copy`가 표시됩니다. 폴더(또는 `..`) 위에 놓으면 그 안으로, 그 밖의 곳에 놓으면 그 창의 현재 폴더로 갑니다. 선택 표시한 항목을 끌면 표시한 항목 전부가 대상입니다.

탭은 끌어서 순서를 바꾸고, 가운데 버튼으로 눌러 닫을 수 있습니다. 열어 둔 탭은 다음 실행 때 복원됩니다. 이름의 앞 글자를 입력하면 해당 항목으로 이동합니다.

## 압축파일

`zip`, `jar`, `tar`, `tar.gz`, `7z` 파일에서 Enter를 누르거나 두 번 클릭하면 폴더처럼 내용을 볼 수 있습니다. 압축파일은 읽기만 하며 바꾸지 않습니다.

| 키 | 동작 |
|---|---|
| Enter | 폴더로 들어가기, 파일은 보기 |
| F3 | 파일 내용 보기(디스크에 풀지 않음) |
| F5 | 선택한 항목을 반대쪽 창의 폴더에 풀기 |
| Backspace | 상위 폴더로, 첫 화면에서는 밖으로 |
| Esc | 압축파일에서 바로 나가기 |

반대쪽 창으로 끌어다 놓아도 풀립니다. 편집, 이동, 삭제, 이름 바꾸기, 새 폴더는 쓸 수 없습니다.

- 암호가 걸린 압축파일은 풀 수 없습니다.
- 7z에서 BCJ2나 PPMd 방식으로 압축한 파일은 풀 수 없습니다. 7z의 최고 압축(`-mx=9`)은 실행 파일(exe, dll 등)에 BCJ2를 씁니다. 같은 압축파일에 있어도 다른 방식으로 압축한 파일은 풀립니다.
- `../`처럼 풀 폴더 밖을 가리키는 경로는 목록에서 빼고 상태 줄에 개수를 표시합니다. 밖을 가리키는 심볼릭 링크는 만들지 않습니다.
- 한글 이름은 UTF-8과 CP949를 자동으로 구분합니다.
- `tar.gz`는 목록을 보려면 끝까지 풀어 봐야 하므로 큰 파일은 여는 데 시간이 걸립니다. 기다리는 동안 취소할 수 있습니다.
- 열어 둔 압축파일이 바뀌면 Ctrl+R로 새로 고치세요.

## 설정(imfile.ini)

실행 파일과 같은 폴더의 `imfile.ini`를 읽고, 끝낼 때 탭과 창 상태를 저장합니다. 파일이 없으면 처음 실행할 때 만듭니다. JAR로 실행하면 JAR가 있는 폴더, `jpackage`로 만든 프로그램은 `ImFile`(Windows는 `ImFile.exe`)이 있는 폴더입니다.

```ini
[Editor]
; F4로 여는 편집기. 비워 두면 설치된 편집기를 찾습니다.
program=C:\Program Files\Notepad++\notepad++.exe

[Colors]
; 확장자=#RRGGBB. 확장자 여러 개는 쉼표로 구분합니다.
zip,7z,rar=#B26A00
java=#1565C0

[LeftTabs]
active=2
tab1=C:\Users
tab2=D:\작업
```

- `[Editor]`와 `[Colors]`는 직접 고치고 ImFile을 다시 실행하면 적용됩니다. ImFile이 실행 중일 때 고쳐도 지워지지 않습니다.
- `[LeftTabs]`, `[RightTabs]`, `[Window]`는 ImFile을 끝낼 때 덮어씁니다. 직접 고치려면 ImFile을 끈 상태에서 하세요.
- `program`에는 프로그램 이름이나 경로만 적습니다. 실행 옵션은 넣을 수 없습니다.
- 선택 표시한 항목은 확장자 색 대신 빨간색으로 보입니다.
- `target` 폴더에서 바로 실행하면 `mvn clean`을 할 때 `imfile.ini`도 지워집니다. 계속 쓰려면 JAR를 다른 폴더로 복사하세요.
- `C:\Program Files`처럼 쓰기 권한이 없는 폴더에 두면 저장할 수 없습니다.

Windows의 속성 열은 R(읽기 전용), H(숨김), L(링크)을 표시합니다.

## 구조

모든 소스는 `src/main/java/imfile`에 있습니다.

| 클래스 | 역할 |
|---|---|
| `Main`, `MainWindow` | 시작, 메뉴, 단축키, 두 창 연결 |
| `TabbedPanel` | 한쪽 창의 탭 관리와 복원 |
| `FilePanel` | 탭 하나의 내용(경로, 목록, 상태 줄, 위치 메뉴) |
| `FileView` | 목록 표시, 키보드와 마우스, 끌어 놓기 |
| `FileList` | 폴더 읽기, 정렬, 선택 표시(UI와 독립) |
| `FileOperation` | 복사/이동/삭제/압축 풀기 엔진(UI와 독립, 작업 스레드에서 실행) |
| `Archive`, `ArchiveTransfer` | 압축파일의 목록과 내용 읽기, 압축파일에서 끌어 놓기 |
| `Trash` | 운영체제별 휴지통 |
| `ProgressDialog`, `BusyDialog`, `Dialogs` | 진행률과 덮어쓰기 확인, 오래 걸리는 읽기, 공통 대화 상자 |
| `Viewer` | F3 보기(UTF-8, CP949, 16진수) |
| `Theme`, `Icons`, `Gtk` | 확장자별 색, 파일 아이콘, SWT에 없는 GTK 기능 |
| `DirectoryWatcher`, `Settings`, `PathUtil` | 폴더 감시, 설정 파일, 경로와 이름 규칙 |

## 알려진 제한

- 파일 작업은 한 번에 하나씩만 실행되며, 그동안 메인 창은 잠깁니다.
- 폴더 목록은 UI 스레드에서 읽으므로 느린 네트워크 드라이브에서는 잠시 멈출 수 있습니다.
- 복사할 때 수정 시각과 권한(Windows는 속성)은 유지하지만 소유자, ACL, 확장 속성은 복사하지 않습니다.
- Linux의 휴지통은 `gio` 명령(GNOME 계열에 기본 포함)을 씁니다.
- Wayland에서 다른 프로그램의 파일을 끌어오면 Shift와 관계없이 복사합니다.
- Windows에서는 읽기 전용 파일을 덮어쓰지 않고 오류로 알려 줍니다.
- Windows에서 폴더는 직접 그린 아이콘으로, 실행 파일은 모두 같은 아이콘으로 표시합니다.
