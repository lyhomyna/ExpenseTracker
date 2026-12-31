$ErrorActionPreference='Stop'
Push-Location $PSScriptRoot
try {
    $env:CGO_ENABLED='0'
    foreach($platform in 'windows/amd64','linux/amd64','darwin/arm64','darwin/amd64','linux/arm64','windows/arm64'){
        $env:GOOS,$env:GOARCH=$platform.Split('/')
        $file="../dist/$platform/tracker"
        if($env:GOOS -eq 'windows'){ $file+='.exe' }
        go build -trimpath -ldflags='-s -w' -o $file .
        if($LASTEXITCODE){throw "Build failed for $platform"}
    }
} finally {
    Remove-Item Env:GOOS,Env:GOARCH,Env:CGO_ENABLED -ErrorAction SilentlyContinue
    Pop-Location
}
