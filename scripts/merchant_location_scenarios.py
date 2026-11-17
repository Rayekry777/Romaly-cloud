"""Public location-resolution parity scenarios without retaining identifiable coordinates."""


def exercise(request):
    cases = []

    def call(name, body, expected=200):
        value = request('POST', '/v1/location/context', body=body, expected=expected)
        case = {'name': name, 'status': expected}
        if isinstance(value, dict):
            case['code'] = value.get('code')
        cases.append(case)
        return value

    missing = call('missing-latitude', {'longitude': 101.749746}, expected=400)
    assert missing['code'] == 'VALIDATION_FAILED'
    out_of_range = call('longitude-out-of-range', {'longitude': 181, 'latitude': 36}, expected=400)
    assert out_of_range['code'] == 'VALIDATION_FAILED'
    unsupported = call('unsupported-location', {'longitude': 0, 'latitude': 0}, expected=400)
    assert unsupported['code'] == 'LOCATION_CITY_UNSUPPORTED'

    xining = call('xining-chengbei', {'longitude': 101.749746, 'latitude': 36.742782, 'accuracy': 30})
    assert xining['data'] == {
        'cityCode': '630100', 'cityName': '西宁', 'districtCode': '630105', 'districtName': '城北区',
        'locationLabel': '西宁 · 城北区', 'longitude': 101.749746, 'latitude': 36.742782,
        'accuracy': 30.0, 'locationStatus': 'READY'
    }
    cases[-1]['location'] = {
        'cityCode': xining['data']['cityCode'], 'districtCode': xining['data']['districtCode'],
        'label': xining['data']['locationLabel'], 'status': xining['data']['locationStatus']
    }

    hangzhou = call('hangzhou-gongshu', {'longitude': 120.149192, 'latitude': 30.316078})
    assert hangzhou['data']['cityCode'] == '330100'
    assert hangzhou['data']['districtCode'] == '330105'
    assert hangzhou['data']['locationLabel'] == '杭州 · 拱墅区'
    assert 'accuracy' not in hangzhou['data'] and 'poiName' not in hangzhou['data']
    cases[-1]['location'] = {
        'cityCode': hangzhou['data']['cityCode'], 'districtCode': hangzhou['data']['districtCode'],
        'label': hangzhou['data']['locationLabel'], 'nullableFieldsOmitted': True
    }
    return cases
