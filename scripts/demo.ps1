param([string]$BaseUrl = 'http://localhost:8081')
$ErrorActionPreference = 'Stop'
function Call-Api($Method, $Path, $Headers, $Body) {
    $request = @{ Method=$Method; Uri="$BaseUrl$Path"; Headers=$Headers }
    if ($null -ne $Body) {
        $request.ContentType = 'application/json; charset=utf-8'
        $request.Body = [Text.Encoding]::UTF8.GetBytes(($Body | ConvertTo-Json -Depth 8))
    }
    $result = Invoke-RestMethod @request
    if ($result.code -ne 1) { throw "$Path : $($result.msg)" }
    return $result.data
}
$admin = Call-Api POST '/api/auth/staff/login' @{} @{username='admin';password='123456'}
$ah = @{token=$admin.token}
$phone = '139' + (Get-Random -Minimum 10000000 -Maximum 99999999)
$member = Call-Api POST '/api/auth/member/register' @{} @{phone=$phone;password='123456';nickname='demo'}
$mh = @{authentication=$member.token}
$null = Call-Api POST '/api/member/wallet/recharge' $mh @{amount='500.00'}
$page = Call-Api GET '/api/admin/connector/page?pageNum=1&pageSize=100' $ah $null
$gun = $page.records | Where-Object { $_.status -eq 1 -and $null -eq $_.currentOrderId } | Select-Object -First 1
if (!$gun) { throw 'No idle connector. Check station/charger availability.' }
$order = Call-Api POST '/api/member/orders' $mh @{stationId=$gun.stationId;chargerId=$gun.chargerId;connectorId=$gun.id}
$id = $order.id
$null = Call-Api POST "/api/admin/orders/$id/start" $ah @{startMeterKwh='1000.0000'}
$null = Call-Api POST "/api/admin/orders/$id/end" $ah @{endMeterKwh='1010.0000'}
$null = Call-Api POST "/api/admin/orders/$id/settle" $ah $null
$null = Call-Api POST "/api/member/orders/$id/pay" $mh $null
$detail = Call-Api GET "/api/member/orders/$id" $mh $null
if ($detail.status -ne 5) { throw 'Expected paid order' }
Write-Output "PASS paid order=$id energy=$($detail.totalEnergyKwh) amount=$($detail.payAmount)"
$bad = Call-Api POST '/api/member/orders' $mh @{stationId=$gun.stationId;chargerId=$gun.chargerId;connectorId=$gun.id}
$id = $bad.id
$null = Call-Api POST "/api/admin/orders/$id/start" $ah @{startMeterKwh='1000.0000'}
$null = Call-Api POST "/api/admin/orders/$id/end" $ah @{endMeterKwh='900.0000'}
$null = Call-Api POST "/api/admin/orders/$id/close-abnormal" $ah @{reason='Demo: meter fault verified; waive this order'}
$closed = Call-Api GET "/api/admin/orders/$id" $ah $null
$wallet = Call-Api GET '/api/member/wallet' $mh $null
if ($closed.status -ne 8 -or [decimal]$wallet.frozenAmount -ne 0) { throw 'Abnormal close did not release funds' }
Write-Output "PASS abnormal close=$id frozen=$($wallet.frozenAmount)"
