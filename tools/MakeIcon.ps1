$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Drawing
$outFile=Join-Path $PSScriptRoot '..\src\Track.App\TrackLab.ico'
$streams=@()
foreach($size in 16,32,48,64,128,256){
    $bitmap=[Drawing.Bitmap]::new($size,$size)
    $g=[Drawing.Graphics]::FromImage($bitmap)
    $g.SmoothingMode='AntiAlias'
    $g.ScaleTransform([single]($size/64),[single]($size/64))
    $shape=[Drawing.Drawing2D.GraphicsPath]::new()
    $shape.AddArc(0,0,24,24,180,90)
    $shape.AddArc(40,0,24,24,270,90)
    $shape.AddArc(40,40,24,24,0,90)
    $shape.AddArc(0,40,24,24,90,90)
    $shape.CloseFigure()
    $brush=[Drawing.SolidBrush]::new([Drawing.ColorTranslator]::FromHtml('#122f40'))
    $g.FillPath($brush,$shape)
    $pen=[Drawing.Pen]::new([Drawing.ColorTranslator]::FromHtml('#5de0b5'),6.5)
    $g.DrawLine($pen,18,49,41,49)
    $g.DrawArc($pen,32,31,18,18,270,180)
    $g.DrawLine($pen,41,31,23,31)
    $g.DrawArc($pen,15,15,16,16,90,180)
    $g.DrawLine($pen,23,15,44,15)
    $g.FillEllipse([Drawing.Brushes]::White,12,43,12,12)
    $g.FillEllipse([Drawing.Brushes]::White,38,9,12,12)
    $stream=[IO.MemoryStream]::new()
    $bitmap.Save($stream,[Drawing.Imaging.ImageFormat]::Png)
    $streams+=@([pscustomobject]@{Size=$size; Image=$stream.ToArray()})
    $stream.Dispose();$g.Dispose();$bitmap.Dispose();$brush.Dispose();$pen.Dispose();$shape.Dispose()
}
$writer=[IO.BinaryWriter]::new([IO.File]::Create($outFile))
try {
    $writer.Write([uint16]0); $writer.Write([uint16]1); $writer.Write([uint16]$streams.Count)
    $offset=6+16*$streams.Count
    foreach($s in $streams){
        $writer.Write([byte]($s.Size%256));$writer.Write([byte]($s.Size%256))
        $writer.Write([uint16]0);$writer.Write([uint16]1);$writer.Write([uint16]32)
        $writer.Write([int]$s.Image.Length);$writer.Write([int]$offset)
        $offset+=$s.Image.Length
    }
    foreach($s in $streams){$writer.Write([byte[]]$s.Image)}
}finally{$writer.Dispose()}
